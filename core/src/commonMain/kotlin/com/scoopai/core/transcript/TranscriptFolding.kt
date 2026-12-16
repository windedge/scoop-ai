package com.scoopai.core.transcript

import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo

/**
 * Third trimmer pass: fold the oldest whole turns once the injected history
 * passes [FOLD_TRIGGER_PERCENT] percent of the char budget, keeping headroom so
 * the folded result never sits on the hard cap.
 *
 * A group runs from one user task message up to the message before the next
 * user task message, tool-result-only user messages included. Folding starts at
 * the oldest group and stops as soon as the estimate fits; the newest group is
 * never folded (it is the turn the model is being asked about). When the newest
 * group alone exceeds the budget, folding leaves it in place and the hard
 * guardrail drops the whole transcript (fail open) instead.
 */
internal object TranscriptFolding {

    private const val FOLD_TRIGGER_PERCENT = 60
    private const val FOLDED_PREFIX = "[earlier turn folded] "
    private const val FOLD_HEAD_CHARS = 200

    fun fold(messages: List<Message>, maxChars: Int): List<Message> {
        if (messages.isEmpty()) return messages
        val starts = groupStarts(messages)
        if (starts.size <= 1) return messages

        val trigger = maxChars * FOLD_TRIGGER_PERCENT / 100
        var chars = TranscriptTruncation.estimateChars(messages)
        if (chars <= trigger) return messages

        val ranges = starts.mapIndexed { index, start ->
            start until (if (index + 1 < starts.size) starts[index + 1] else messages.size)
        }
        var foldCount = 0
        while (chars > trigger && foldCount < ranges.size - 1) {
            val range = ranges[foldCount]
            chars += TranscriptTruncation.estimateChars(listOf(foldedPlaceholder(messages, range))) -
                TranscriptTruncation.estimateChars(messages.subList(range.first, range.last + 1))
            foldCount++
        }
        if (foldCount == 0) return messages

        val folded = mutableListOf<Message>()
        ranges.forEachIndexed { index, range ->
            if (index < foldCount) {
                folded += foldedPlaceholder(messages, range)
            } else {
                folded += messages.subList(range.first, range.last + 1)
            }
        }
        return folded
    }

    private fun groupStarts(messages: List<Message>): List<Int> {
        val starts = messages.indices.filter { isTaskMessage(messages[it]) }.toMutableList()
        if (starts.firstOrNull() != 0) starts.add(0, 0)
        return starts
    }

    private fun isTaskMessage(message: Message): Boolean =
        message is Message.User && message.parts.none { it is MessagePart.Tool.Result }

    private fun foldedPlaceholder(messages: List<Message>, range: IntRange): Message {
        val head = messages.subList(range.first, range.last + 1)
            .flatMap { it.parts.filterIsInstance<MessagePart.Text>() }
            .joinToString(" ") { it.text }
            .take(FOLD_HEAD_CHARS)
        val metaInfo = (messages[range.first] as? Message.User)?.metaInfo ?: RequestMetaInfo.Empty
        return Message.User(FOLDED_PREFIX + head, metaInfo = metaInfo)
    }
}
