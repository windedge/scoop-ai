@file:OptIn(ExperimentalTime::class)

package com.scoopai.core.transcript

import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import kotlin.time.ExperimentalTime

/**
 * Last trimmer pass: make the injected history a valid tool conversation.
 *
 * A call without a result is rejected by the providers, and the cancellation
 * path routinely leaves one behind (the run can be stopped between an assistant
 * turn with `Tool.Call` parts and the node that appends their results).
 */
internal object ToolPairRepair {

    /**
     * Replacement result for a call whose execution never completed. The
     * wording matters: a bare "cancelled" reads as a user rejection to the model.
     */
    internal const val CANCELLED_TOOL_RESULT: String =
        "cancelled: tool execution was interrupted, result unavailable; re-invoke if needed"

    private class PendingCall(
        val messageIndex: Int,
        val part: MessagePart.Tool.Call,
        val metaInfo: RequestMetaInfo,
    )

    /**
     * Pairs every assistant tool call with the result that follows it and
     * synthesizes a cancelled result for calls left without one; results without
     * a call are dropped. Ids pair by id; null ids pair by order of appearance.
     */
    fun repair(messages: List<Message>): List<Message> {
        val pending = mutableListOf<PendingCall>()
        val matched = mutableSetOf<Int>()
        val orphanResults = mutableSetOf<Pair<Int, Int>>()
        messages.forEachIndexed { messageIndex, message ->
            when (message) {
                is Message.Assistant -> message.parts.forEach { part ->
                    if (part is MessagePart.Tool.Call) {
                        pending += PendingCall(messageIndex, part, RequestMetaInfo(message.metaInfo.timestamp))
                    }
                }

                is Message.User -> message.parts.forEachIndexed { partIndex, part ->
                    if (part !is MessagePart.Tool.Result) return@forEachIndexed
                    val match = pending.withIndex().firstOrNull { (index, candidate) ->
                        index !in matched && when {
                            part.id != null && candidate.part.id != null -> part.id == candidate.part.id
                            part.id == null && candidate.part.id == null -> true
                            else -> false
                        }
                    }?.index ?: -1
                    if (match >= 0) matched += match else orphanResults += messageIndex to partIndex
                }

                is Message.System -> Unit
            }
        }

        val repaired = mutableListOf<Message>()
        messages.forEachIndexed { messageIndex, message ->
            var emit: Message? = message
            if (message is Message.User && orphanResults.any { it.first == messageIndex }) {
                val kept = message.parts.filterIndexed { partIndex, _ -> (messageIndex to partIndex) !in orphanResults }
                emit = if (kept.isEmpty()) null else message.copy(parts = kept)
            }
            emit?.let(repaired::add)

            val dangling = pending.filterIndexed { index, call ->
                index !in matched && call.messageIndex == messageIndex
            }
            if (dangling.isNotEmpty()) {
                repaired += Message.User(
                    parts = dangling.map { call ->
                        MessagePart.Tool.Result(
                            id = call.part.id,
                            tool = call.part.tool,
                            output = CANCELLED_TOOL_RESULT,
                            isError = true,
                        )
                    },
                    metaInfo = dangling.first().metaInfo,
                )
            }
        }
        return repaired
    }
}
