package com.scoopai.core.transcript

import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import ai.koog.prompt.message.ResponseMetaInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Budget, truncation, folding and pair-repair contract of [TranscriptTrimmer].
 * Everything here is a pure function of the message list, so each rule is
 * asserted directly instead of through a generator run.
 */
@OptIn(ExperimentalTime::class)
class TranscriptTrimmerTest {

    private val time = Clock.System.now()

    private fun user(text: String) = Message.User(text, metaInfo = RequestMetaInfo(time))

    private fun assistantText(text: String) = Message.Assistant(text, metaInfo = ResponseMetaInfo(time))

    private fun toolCall(id: String?, tool: String = "fetchWebPage", args: String = "{}") =
        MessagePart.Tool.Call(id = id, tool = tool, args = args)

    private fun callMessage(vararg calls: MessagePart.Tool.Call) =
        Message.Assistant(parts = calls.toList(), metaInfo = ResponseMetaInfo(time))

    private fun toolResult(id: String?, output: String, tool: String = "fetchWebPage") =
        MessagePart.Tool.Result(id = id, tool = tool, output = output)

    private fun resultMessage(vararg results: MessagePart.Tool.Result) =
        Message.User(parts = results.toList(), metaInfo = RequestMetaInfo(time))

    private fun attachment(base64: String) = MessagePart.Attachment(
        source = ai.koog.prompt.message.AttachmentSource.Image(
            content = ai.koog.prompt.message.AttachmentContent.Binary.Base64(base64),
            format = "png",
        )
    )

    private fun resultsIn(messages: List<Message>): List<MessagePart.Tool.Result> =
        messages.flatMap { it.parts.filterIsInstance<MessagePart.Tool.Result>() }

    private fun texts(messages: List<Message>): List<String> =
        messages.flatMap { message -> message.parts.filterIsInstance<MessagePart.Text>().map { it.text } }

    private fun allParts(messages: List<Message>): List<MessagePart> = messages.flatMap { message ->
        message.parts.flatMap { part ->
            if (part is MessagePart.Tool.Result) listOf(part) + part.parts else listOf(part)
        }
    }

    private fun chars(messages: List<Message>): Int = texts(messages).sumOf { it.length }

    // ---------------------------------------------------------------------
    // Systems and attachments
    // ---------------------------------------------------------------------

    @Test
    fun `system messages never enter the prior context`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                Message.System("engine system prompt", metaInfo = RequestMetaInfo(time)),
                user("task"),
                assistantText("ok"),
            )
        )

        assertNotNull(trimmed)
        assertTrue(trimmed.none { it is Message.System }, "system message leaked into prior context: $trimmed")
        assertEquals(2, trimmed.size)
    }

    @Test
    fun `attachments are stripped and do not trip the char guardrail`() {
        val bigBase64 = "A".repeat(60_000)
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                Message.User(
                    parts = listOf(MessagePart.Text("what is wrong with this screenshot?"), attachment(bigBase64)),
                    metaInfo = RequestMetaInfo(time),
                ),
                assistantText("the bin entry looks wrong"),
            )
        )

        assertNotNull(trimmed, "an attachment-only surplus must not drop the prior context")
        assertTrue(trimmed.flatMap { it.parts }.none { it is MessagePart.Attachment }, "attachment survived trim")
        assertTrue(texts(trimmed).any { it.contains("what is wrong with this screenshot?") })
    }

    @Test
    fun `a tool result with a nested attachment does not bypass the guardrail`() {
        val bigBase64 = "B".repeat(60_000)
        val nestedResult = MessagePart.Tool.Result(
            id = "call-1",
            tool = "fetchWebPage",
            parts = listOf(MessagePart.Text("normal tool output"), attachment(bigBase64)),
        )
        val messages = listOf(
            user("task"),
            callMessage(toolCall("call-1")),
            resultMessage(nestedResult),
        )
        assertTrue(
            TranscriptTruncation.estimateChars(messages) > 60_000,
            "a nested attachment must count its base64 length in the char estimate",
        )

        val trimmed = TranscriptTrimmer.trim(messages)

        assertNotNull(trimmed, "a nested attachment must not trip the guardrail after stripping")
        assertTrue(
            allParts(trimmed).none { it is MessagePart.Attachment },
            "nested attachment survived trim: $trimmed",
        )
        assertEquals("normal tool output", resultsIn(trimmed).single().output)
    }

    @Test
    fun `reasoning parts are dropped instead of eating the budget`() {
        val reasoning = MessagePart.Reasoning(content = listOf("R".repeat(60_000)))
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                Message.Assistant(
                    parts = listOf(reasoning, MessagePart.Text("kept answer")),
                    metaInfo = ResponseMetaInfo(time),
                ),
            )
        )

        assertNotNull(trimmed, "a reasoning-heavy turn must not drop the prior context")
        assertTrue(
            trimmed.flatMap { it.parts }.none { it is MessagePart.Reasoning },
            "reasoning must not be replayed into the next session: $trimmed",
        )
        assertTrue(texts(trimmed).any { it == "kept answer" }, "the answer next to the reasoning must survive")
    }

    // ---------------------------------------------------------------------
    // Truncation
    // ---------------------------------------------------------------------

    @Test
    fun `native tool result is truncated to 240 chars`() {
        val raw = "R".repeat(5_000)
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(toolCall("call-1")),
                resultMessage(toolResult("call-1", raw)),
            )
        )

        assertNotNull(trimmed)
        val result = resultsIn(trimmed).single()
        assertTrue(result.output.startsWith("R".repeat(240)), "truncated result must keep the head")
        assertTrue(result.output.contains("truncated"), "truncated result must carry a marker: ${result.output}")
        assertTrue(result.output.length < 300, "truncated result is too long: ${result.output.length}")
    }

    @Test
    fun `tool call args are preserved verbatim`() {
        val args = """{"url":"https://example.com/${"x".repeat(1_000)}"}"""
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(toolCall("call-1", args = args)),
            )
        )

        assertNotNull(trimmed)
        val call = trimmed.flatMap { it.parts }.filterIsInstance<MessagePart.Tool.Call>().single()
        assertEquals(args, call.args)
        // The call is dangling and must be paired with a synthesized result.
        assertTrue(resultsIn(trimmed).single().output.startsWith("cancelled:"))
    }

    @Test
    fun `missing tool json wrapper has its tool_result truncated`() {
        val page = "P".repeat(50_000)
        val wrapper = """{"tool_call_id":"call-1","tool_name":"fetchWebPage","tool_result":"$page"}"""
        val trimmed = TranscriptTrimmer.trim(
            listOf(user(wrapper), assistantText("next"))
        )

        assertNotNull(trimmed)
        val wrapped = texts(trimmed).first { it.contains("tool_result") }
        assertTrue(wrapped.length <= 400, "wrapped tool result is too long: ${wrapped.length}")
        assertTrue(wrapped.contains("fetchWebPage"), "wrapper must keep the tool name: $wrapped")
        assertTrue(wrapped.contains("truncated"), "wrapper must carry a truncation marker: $wrapped")
        assertFalse(wrapped.contains("P".repeat(241)), "wrapper must not keep the untruncated payload")
    }

    @Test
    fun `missing tool json wrapper is left alone when already small`() {
        val wrapper = """{"tool_call_id":"call-1","tool_name":"fetchWebPage","tool_result":"ok"}"""
        val trimmed = TranscriptTrimmer.trim(listOf(user(wrapper), assistantText("next")))

        assertNotNull(trimmed)
        assertEquals(wrapper, texts(trimmed).first())
    }

    @Test
    fun `user and assistant text is capped at 2000 chars`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("U".repeat(10_000)),
                assistantText("A".repeat(10_000)),
            )
        )

        assertNotNull(trimmed)
        val userText = texts(trimmed).first()
        val assistantText = texts(trimmed).last()
        assertEquals("U".repeat(2_000), userText.take(2_000))
        assertEquals("A".repeat(2_000), assistantText.take(2_000))
        assertTrue(userText.contains("truncated"))
        assertTrue(assistantText.contains("truncated"))
        assertTrue(userText.length < 2_100, "user text is too long: ${userText.length}")
        assertTrue(assistantText.length < 2_100, "assistant text is too long: ${assistantText.length}")
    }

    // ---------------------------------------------------------------------
    // Dangling tool calls and orphan results
    // ---------------------------------------------------------------------

    @Test
    fun `dangling tool call gets a cancelled result right after the assistant message`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(toolCall("call-1", tool = "fetchRepoInfo")),
            )
        )

        assertNotNull(trimmed)
        assertEquals(3, trimmed.size)
        val repaired = (trimmed[2] as Message.User).parts.filterIsInstance<MessagePart.Tool.Result>().single()
        assertEquals("call-1", repaired.id)
        assertEquals("fetchRepoInfo", repaired.tool)
        assertTrue(repaired.output.startsWith("cancelled:"), repaired.output)
        assertTrue(repaired.output.contains("re-invoke if needed"), repaired.output)
    }

    @Test
    fun `whole lost batch gets one cancelled result per call`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(
                    toolCall("call-1", tool = "fetchRepoInfo"),
                    toolCall("call-2", tool = "listReleaseAssets"),
                    toolCall("call-3", tool = "fetchWebPage"),
                ),
            )
        )

        assertNotNull(trimmed)
        val repaired = resultsIn(trimmed)
        assertEquals(listOf("call-1", "call-2", "call-3"), repaired.map { it.id })
        assertEquals(listOf("fetchRepoInfo", "listReleaseAssets", "fetchWebPage"), repaired.map { it.tool })
        assertTrue(repaired.all { it.output.startsWith("cancelled:") }, "every call needs a cancelled result")
    }

    @Test
    fun `null id calls pair with null id results by position`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(toolCall(null, tool = "fetchRepoInfo"), toolCall(null, tool = "fetchWebPage")),
                resultMessage(toolResult(null, "ok", tool = "fetchRepoInfo")),
            )
        )

        assertNotNull(trimmed)
        assertEquals(1, resultsIn(trimmed).count { it.output.startsWith("cancelled:") })
        assertEquals(
            "fetchWebPage",
            resultsIn(trimmed).first { it.output.startsWith("cancelled:") }.tool,
            "the second null id call is the unpaired one",
        )
    }

    @Test
    fun `already paired null id calls are left untouched`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(toolCall(null, tool = "fetchRepoInfo"), toolCall(null, tool = "fetchWebPage")),
                resultMessage(toolResult(null, "one", tool = "fetchRepoInfo"), toolResult(null, "two", tool = "fetchWebPage")),
            )
        )

        assertNotNull(trimmed)
        val results = resultsIn(trimmed)
        assertEquals(2, results.size, "both paired results survive: ${results.map { it.output }}")
        assertTrue(results.none { it.output.startsWith("cancelled:") }, "no repair expected when every call is paired")
    }

    @Test
    fun `orphan tool result is dropped`() {
        val trimmed = TranscriptTrimmer.trim(
            listOf(
                user("task"),
                callMessage(toolCall("call-1", tool = "fetchRepoInfo")),
                resultMessage(toolResult("call-1", "paired", tool = "fetchRepoInfo"), toolResult("call-9", "orphan", tool = "fetchWebPage")),
            )
        )

        assertNotNull(trimmed)
        val outputs = resultsIn(trimmed).map { it.output }
        assertEquals(listOf("paired"), outputs, "the orphan result must be dropped, got: $outputs")
    }

    // ---------------------------------------------------------------------
    // Budget: folding and the hard guardrail
    // ---------------------------------------------------------------------

    @Test
    fun `oldest groups fold until the budget fits and the newest group stays`() {
        val messages = mutableListOf<Message>()
        repeat(6) { group ->
            messages += user("task-$group ${"u".repeat(100)}")
            repeat(3) { round ->
                messages += assistantText("turn-$group-$round ${"a".repeat(2_000)}")
            }
        }

        val trimmed = TranscriptTrimmer.trim(messages)

        assertNotNull(trimmed)
        assertTrue(
            trimmed.first().textContent().startsWith("[earlier turn folded]"),
            "the oldest group must fold into a placeholder, got: ${trimmed.first().textContent().take(80)}",
        )
        assertTrue(trimmed.first().textContent().contains("task-0"), "the placeholder keeps the group head")
        val joined = texts(trimmed).joinToString("\n")
        assertTrue(joined.contains("turn-5-2"), "the newest group must survive verbatim")
        assertFalse(joined.contains("turn-0-2"), "the folded group content must be gone")
        assertTrue(chars(trimmed) < chars(messages), "folding must shrink the context")
    }

    @Test
    fun `folding starts at sixty percent of the char guardrail and keeps the context`() {
        val messages = mutableListOf<Message>()
        messages += user("task-old ${"u".repeat(100)}")
        repeat(9) { round -> messages += assistantText("old-$round ${"a".repeat(1_990)}") }
        messages += user("task-new")
        messages += assistantText("new-0 ${"b".repeat(1_990)}")
        val rawChars = chars(messages)
        assertTrue(rawChars > 19_200 && rawChars < 32_000, "fixture must sit between the fold trigger and the cap: $rawChars")

        val trimmed = TranscriptTrimmer.trim(messages)

        assertNotNull(trimmed, "folding must bring the context under the cap, not drop it")
        assertTrue(
            trimmed.first().textContent().startsWith("[earlier turn folded]"),
            "the oldest group must fold once the context passes the trigger: ${trimmed.first().textContent().take(80)}",
        )
        val joined = texts(trimmed).joinToString("\n")
        assertTrue(joined.contains("new-0"), "the newest group must survive verbatim")
    }

    @Test
    fun `newest group is never folded`() {
        val messages = mutableListOf<Message>()
        messages += user("task-old")
        repeat(20) { round -> messages += assistantText("old-$round ${"a".repeat(2_000)}") }
        messages += user("task-new")
        repeat(10) { round -> messages += assistantText("new-$round ${"b".repeat(2_000)}") }

        val trimmed = TranscriptTrimmer.trim(messages)

        assertNotNull(trimmed)
        val joined = texts(trimmed).joinToString("\n")
        assertTrue(joined.contains("new-9"), "the newest group must survive verbatim")
        assertFalse(joined.contains("old-2 "), "the folded group content must be gone")
        assertTrue(trimmed.first().textContent().startsWith("[earlier turn folded]"))
    }

    @Test
    fun `context above the char guardrail is dropped entirely`() {
        val messages = mutableListOf<Message>()
        messages += user("task")
        repeat(20) { round -> messages += assistantText("turn-$round ${"a".repeat(2_000)}") }

        assertNull(
            TranscriptTrimmer.trim(messages),
            "more than ${TranscriptTrimmer.PRIOR_CONTEXT_MAX_CHARS} chars must fail open to null",
        )
    }

    @Test
    fun `small context passes through`() {
        val messages = listOf(user("task"), assistantText("ok"))
        assertEquals(messages, TranscriptTrimmer.trim(messages))
    }
}
