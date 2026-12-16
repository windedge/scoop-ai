package com.scoopai.core.transcript

import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart

/**
 * First trimmer pass: drop everything that must never reach the next session.
 *
 * System messages belong to the run that wrote them and would fight the fresh
 * one. Attachments are the previous turn's images: one base64 screenshot already
 * exceeds the whole char budget, and a stale screenshot is worthless anyway.
 * Reasoning is deleted rather than truncated: providers ignore foreign reasoning
 * payloads, and a single reasoning block can be bigger than the entire budget.
 */
internal object TranscriptAttachments {

    private const val ATTACHMENT_OMITTED = "[attachment omitted]"

    fun strip(messages: List<Message>): List<Message> = messages.mapNotNull(::stripTransientParts)

    private fun stripTransientParts(message: Message): Message? = when (message) {
        is Message.System -> null

        is Message.User -> {
            val kept: List<MessagePart.RequestPart> = message.parts.mapNotNull { part ->
                stripNestedPart(part) as? MessagePart.RequestPart
            }
            message.copy(parts = if (kept.isEmpty()) listOf(MessagePart.Text(ATTACHMENT_OMITTED)) else kept)
        }

        is Message.Assistant -> {
            val kept: List<MessagePart.ResponsePart> = message.parts.mapNotNull { part ->
                stripNestedPart(part) as? MessagePart.ResponsePart
            }
            // Nothing left once the reasoning is gone: an empty assistant turn
            // would be rejected by the providers, so drop the message instead.
            if (kept.isEmpty()) null else message.copy(parts = kept)
        }
    }

    private fun stripNestedPart(part: MessagePart): MessagePart? = when (part) {
        is MessagePart.Attachment, is MessagePart.Reasoning -> null
        is MessagePart.Tool.Result -> {
            val kept: List<MessagePart.ContentPart> = part.parts.mapNotNull { nested ->
                stripNestedPart(nested) as? MessagePart.ContentPart
            }
            part.copy(parts = if (kept.isEmpty()) listOf(MessagePart.Text(ATTACHMENT_OMITTED)) else kept)
        }
        else -> part
    }
}
