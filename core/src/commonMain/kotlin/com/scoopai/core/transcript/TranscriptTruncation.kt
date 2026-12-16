package com.scoopai.core.transcript

import ai.koog.prompt.message.AttachmentContent
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Second trimmer pass: cap the length of every text payload, and own the char
 * estimation the folding and guardrail steps measure with.
 */
internal object TranscriptTruncation {

    internal const val TOOL_RESULT_MAX_CHARS: Int = 240
    internal const val MESSAGE_TEXT_MAX_CHARS: Int = 2_000

    fun truncate(messages: List<Message>): List<Message> = messages.map(::truncateMessage)

    /**
     * Injected size in chars, counting attachment base64 length and reasoning
     * defensively even though both no longer survive the first pass.
     */
    fun estimateChars(messages: List<Message>): Int = messages.sumOf { message ->
        message.parts.sumOf(::partChars)
    }

    private fun truncateMessage(message: Message): Message = when (message) {
        is Message.User -> message.copy(parts = message.parts.map(::truncateRequestPart))
        is Message.Assistant -> message.copy(parts = message.parts.map(::truncateResponsePart))
        is Message.System -> message
    }

    private fun truncateRequestPart(part: MessagePart.RequestPart): MessagePart.RequestPart =
        truncatePart(part).let { it as? MessagePart.RequestPart ?: part }

    private fun truncateResponsePart(part: MessagePart.ResponsePart): MessagePart.ResponsePart =
        truncatePart(part).let { it as? MessagePart.ResponsePart ?: part }

    private fun truncatePart(part: MessagePart): MessagePart = when (part) {
        is MessagePart.Tool.Result -> {
            val output = part.output
            if (output.length <= TOOL_RESULT_MAX_CHARS) {
                part
            } else {
                MessagePart.Tool.Result(
                    id = part.id,
                    tool = part.tool,
                    output = truncate(output, TOOL_RESULT_MAX_CHARS),
                    isError = part.isError,
                    cacheControl = part.cacheControl,
                )
            }
        }

        is MessagePart.Text -> MessagePart.Text(
            text = truncateToolResultWrapper(part.text) ?: truncate(part.text, MESSAGE_TEXT_MAX_CHARS),
            cacheControl = part.cacheControl,
        )

        else -> part
    }

    /**
     * Koog's Missing(JSON) strategy rewrites tool calls/results that are not in
     * the sending subgraph's tool whitelist into a text wrapper
     * `{"tool_call_id":...,"tool_name":...,"tool_result":<raw>}`. The raw result
     * inside it is never truncated by Koog, so a fetched web page would still be
     * injected in full; rewrite it here. Returns null when the text is not such a
     * wrapper or needs no truncation.
     */
    private fun truncateToolResultWrapper(text: String): String? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("{")) return null
        val obj: JsonObject = try {
            Json.parseToJsonElement(trimmed).jsonObject
        } catch (_: Exception) {
            return null
        }
        val name = (obj["tool_name"] as? JsonPrimitive)?.contentOrNull ?: return null
        val result = (obj["tool_result"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (result.length <= TOOL_RESULT_MAX_CHARS) return null
        val id = (obj["tool_call_id"] as? JsonPrimitive)?.contentOrNull
        // The payload is emitted unquoted on purpose: after truncation the field
        // value is no longer a parseable JSON string, and the model only needs to
        // read it.
        return buildString {
            append("{\"tool_call_id\":")
            append(if (id == null) "null" else JsonPrimitive(id).toString())
            append(",\"tool_name\":")
            append(JsonPrimitive(name).toString())
            append(",\"tool_result\": ")
            append(truncate(result, TOOL_RESULT_MAX_CHARS))
            append("}")
        }
    }

    internal fun truncateToolResultOutput(output: String): String = truncate(output, TOOL_RESULT_MAX_CHARS)

    private fun truncate(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max) + "...(truncated ${text.length - max} chars)"

    private fun partChars(part: MessagePart): Int = when (part) {
        is MessagePart.Text -> part.text.length
        is MessagePart.Tool.Call -> part.tool.length + part.args.length
        is MessagePart.Tool.Result -> part.tool.length + part.parts.sumOf(::partChars)
        is MessagePart.Reasoning -> part.content.sumOf { it.length }
        is MessagePart.Attachment -> attachmentChars(part.source.content)
    }

    private fun attachmentChars(content: AttachmentContent): Int = when (content) {
        is AttachmentContent.Binary.Base64 -> content.base64.length
        is AttachmentContent.Binary.Bytes -> content.asBase64().length
        is AttachmentContent.PlainText -> content.text.length
        is AttachmentContent.URL -> content.url.length
    }
}
