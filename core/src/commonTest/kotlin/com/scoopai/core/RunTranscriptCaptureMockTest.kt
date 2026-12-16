package com.scoopai.core

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.agents.core.tools.annotations.InternalAgentToolsApi
import ai.koog.agents.ext.agent.FinishTool
import ai.koog.agents.testing.tools.getMockExecutor
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.ModerationResult
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.prompt.streaming.StreamFrame
import ai.koog.serialization.JSONElement
import ai.koog.serialization.JSONLiteral
import ai.koog.serialization.JSONObject
import ai.koog.serialization.JSONSerializer
import ai.koog.serialization.kotlinx.KotlinxSerializer
import ai.koog.serialization.typeToken
import com.scoopai.core.agent.AnalyzeOutput
import com.scoopai.core.agent.AnalyzeStatus
import com.scoopai.core.agent.AssetEntry
import com.scoopai.core.agent.ResearchOutput
import com.scoopai.core.agent.ResearchStatus
import com.scoopai.core.agent.WindowsAsset
import com.scoopai.core.transcript.RunTranscriptCodec
import com.scoopai.core.transcript.TranscriptTrimmer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * End-to-end capture contract: the engine exports the last prompt snapshot of a
 * run through [SessionCallbacks.onTranscript] on both the success and the
 * cancellation path, and a throwing host callback never swallows the CE.
 */
@OptIn(ExperimentalTime::class)
class RunTranscriptCaptureMockTest {

    @OptIn(InternalAgentToolsApi::class)
    private val researchFinishTool = FinishTool<ResearchOutput>(typeToken<ResearchOutput>())

    @OptIn(InternalAgentToolsApi::class)
    private val analyzeFinishTool = FinishTool<AnalyzeOutput>(typeToken<AnalyzeOutput>())

    @OptIn(InternalAgentToolsApi::class)
    private val generateFinishTool = FinishTool<String>(typeToken<String>())

    private val manifestJson =
        """{"version":"10.2.0","architecture":{"64bit":{"url":"https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip","hash":"abc123"}},"bin":["fd.exe"]}"""

    private val model = ai.koog.prompt.executor.clients.deepseek.DeepSeekModels.DeepSeekV4Flash

    private fun researchResult() = ResearchOutput(
        status = ResearchStatus.OK,
        project = "sharkdp/fd",
        version = "10.2.0",
        windows_assets = listOf(
            WindowsAsset(
                url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                architecture = "64bit",
                asset_type = "zip",
                source = "release_api",
            )
        ),
    )

    private fun analyzeResult() = AnalyzeOutput(
        status = AnalyzeStatus.OK,
        strategy = "portable_zip",
        entries = listOf(
            AssetEntry(
                architecture = "64bit",
                url = "https://github.com/sharkdp/fd/releases/download/v10.2.0/fd-v10.2.0-x86_64-pc-windows-msvc.zip",
                hash = "abc123",
            )
        ),
        bin = emptyList(),
    )

    private fun successExecutor() = getMockExecutor {
        mockLLMToolCall(researchFinishTool, researchResult()) onRequestContains "RESEARCH phase"
        mockLLMToolCall(analyzeFinishTool, analyzeResult()) onRequestContains "ANALYSIS phase"
        mockLLMToolCall(generateFinishTool, manifestJson) onRequestContains "GENERATE phase"
        mockLLMAnswer("""{"approved":true,"issues":[],"summary":"No issues found. Manifest looks good."}""") onCondition { text ->
            text.trim().startsWith("{")
        }
        mockLLMAnswer("").asDefaultResponse
    }

    @Test
    fun `successful run exports a transcript with the untruncated tool result`() = runBlocking {
        val transcripts = mutableListOf<String>()
        val generator = ScoopManifestGenerator(
            promptExecutor = successExecutor(),
            model = model,
            toolRegistry = ToolRegistry {},
            maxIterations = 50,
            callbacks = SessionCallbacks(onTranscript = { transcripts.add(it) }),
        )

        generator.generate("https://github.com/sharkdp/fd")

        assertEquals(1, transcripts.size, "the transcript must be exported exactly once, from the run finally block")
        val messages = RunTranscriptCodec.decode(transcripts.single(), KotlinxSerializer())
        assertNotNull(messages, "exported transcript must decode back to messages")
        val toolResults = messages.flatMap { message -> message.parts.filterIsInstance<MessagePart.Tool.Result>() }
        assertTrue(toolResults.isNotEmpty(), "the transcript must carry tool results")
        val finishResult = toolResults.last()
        assertTrue(
            finishResult.output.contains("fd.exe"),
            "the exported transcript must keep the raw tool result, got: ${finishResult.output}",
        )
        assertTrue(
            toolResults.none { it.output.contains("... (truncated") },
            "the export path must not truncate; trimming happens on injection",
        )
    }

    @Test
    fun `cancelled run still exports the last snapshot`() = runBlocking {
        val transcripts = mutableListOf<String>()
        val secondCallEntered = CompletableDeferred<Unit>()
        val executor = HangingSecondCallExecutor(secondCallEntered)
        val generator = ScoopManifestGenerator(
            promptExecutor = executor,
            model = model,
            toolRegistry = ToolRegistry { tools(listOf(echoTool("fetchWebPage", "PAGE-BODY-MARKER"))) },
            maxIterations = 50,
            callbacks = SessionCallbacks(onTranscript = { transcripts.add(it) }),
        )

        val job = launch { generator.generate("https://github.com/sharkdp/fd") }
        secondCallEntered.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled, "the run must observe the cancellation")
        assertEquals(1, transcripts.size, "the cancellation path must still export a snapshot")
        val messages = RunTranscriptCodec.decode(transcripts.single(), KotlinxSerializer())
        assertNotNull(messages, "the cancelled-run snapshot must decode")
        val resultOutputs = messages.flatMap { m -> m.parts.filterIsInstance<MessagePart.Tool.Result>() }
            .map { it.output }
        assertTrue(
            resultOutputs.any { it.contains("PAGE-BODY-MARKER") },
            "the snapshot must contain the completed tool round, got: $resultOutputs",
        )
        assertTrue(
            messages.any { message ->
                message.parts.filterIsInstance<MessagePart.Tool.Call>().any { it.tool == "fetchWebPage" }
            },
            "the snapshot must contain the tool call of the completed round",
        )

        val trimmed = TranscriptTrimmer.trim(messages)
        assertNotNull(trimmed, "the cancelled snapshot must trim into a valid prior context")
        val calls = trimmed.flatMap { it.parts }.filterIsInstance<MessagePart.Tool.Call>()
        val resultIds = trimmed.flatMap { it.parts }.filterIsInstance<MessagePart.Tool.Result>().map { it.id }.toSet()
        assertTrue(calls.isNotEmpty(), "the trimmed snapshot still carries the completed tool call")
        calls.forEach { call ->
            assertTrue(
                call.id != null && call.id in resultIds,
                "dangling tool call after trim: ${call.id}",
            )
        }
    }

    @Test
    fun `throwing transcript callback does not swallow the cancellation`() = runBlocking {
        val transcripts = mutableListOf<String>()
        val secondCallEntered = CompletableDeferred<Unit>()
        val executor = HangingSecondCallExecutor(secondCallEntered)
        var thrown: Throwable? = null
        val generator = ScoopManifestGenerator(
            promptExecutor = executor,
            model = model,
            toolRegistry = ToolRegistry { tools(listOf(echoTool("fetchWebPage", "PAGE-BODY-MARKER"))) },
            maxIterations = 50,
            callbacks = SessionCallbacks(
                onTranscript = { transcripts.add(it); error("host callback failure") }
            ),
        )

        val job = launch {
            try {
                generator.generate("https://github.com/sharkdp/fd")
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }
        secondCallEntered.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled, "the callback exception must not cancel or replace the CE")
        assertTrue(thrown is CancellationException, "the caller must see the original CE, got: $thrown")
        assertEquals(1, transcripts.size, "the callback must have been invoked before it threw")
    }

    // ---------------------------------------------------------------------
    // Test doubles
    // ---------------------------------------------------------------------

    /** First LLM call asks for one real tool; the second call hangs until cancelled. */
    private class HangingSecondCallExecutor(
        private val secondCallEntered: CompletableDeferred<Unit>,
    ) : PromptExecutor() {
        private var calls = 0

        override suspend fun execute(
            prompt: Prompt,
            model: LLModel,
            tools: List<ToolDescriptor>,
        ): Message.Assistant {
            calls++
            if (calls == 1) {
                return Message.Assistant(
                    parts = listOf(
                        MessagePart.Tool.Call(
                            id = "call-1",
                            tool = "fetchWebPage",
                            args = """{"url":"https://example.com/page"}""",
                        )
                    ),
                    metaInfo = ResponseMetaInfo(Clock.System.now()),
                )
            }
            secondCallEntered.complete(Unit)
            awaitCancellation()
        }

        override fun executeStreaming(
            prompt: Prompt,
            model: LLModel,
            tools: List<ToolDescriptor>,
        ): Flow<StreamFrame> = emptyFlow()

        override suspend fun moderate(prompt: Prompt, model: LLModel): ModerationResult =
            ModerationResult(isHarmful = false, categories = emptyMap())

        override fun close() = Unit
    }

    /** Minimal tool stub that always returns [payload], so tool results are recognizable. */
    private fun echoTool(name: String, payload: String): Tool<String, String> = object : Tool<String, String>(
        argsType = typeToken<String>(),
        resultType = typeToken<String>(),
        descriptor = ToolDescriptor(
            name = name,
            description = "test stub",
            requiredParameters = listOf(
                ToolParameterDescriptor(name = "url", description = "url", type = ToolParameterType.String),
            ),
        ),
    ) {
        override fun decodeArgs(rawArgs: JSONObject, serializer: JSONSerializer): String = ""
        override fun encodeArgs(args: String, serializer: JSONSerializer): JSONObject = JSONObject(emptyMap())
        override fun encodeResult(result: String, serializer: JSONSerializer): JSONElement =
            JSONLiteral(result, isString = true)

        override fun decodeResult(rawResult: JSONElement, serializer: JSONSerializer): String = ""
        override suspend fun execute(args: String): String = payload
    }
}
