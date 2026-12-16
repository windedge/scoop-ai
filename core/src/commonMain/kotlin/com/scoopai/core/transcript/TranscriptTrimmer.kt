package com.scoopai.core.transcript

import ai.koog.prompt.message.Message

/**
 * Turns a previous run's raw transcript into a bounded message prefix for the
 * next session. Pure function of the message list: no I/O, no clock, no model.
 *
 * Orchestration only; each pass owns one rule:
 * [TranscriptAttachments] strips what must never be replayed, [TranscriptTruncation]
 * caps payloads, [TranscriptFolding] folds old turns, [ToolPairRepair] makes the
 * tool conversation valid, and the hard char guardrail runs last.
 * [trim] returns null when the result cannot be injected safely; callers must
 * then behave exactly as if no history had been passed.
 */
object TranscriptTrimmer {

    /** Hard cap on the injected history, measured after attachments are stripped. */
    const val PRIOR_CONTEXT_MAX_CHARS: Int = 32_000

    fun trim(messages: List<Message>): List<Message>? {
        val stripped = TranscriptAttachments.strip(messages)
        val truncated = TranscriptTruncation.truncate(stripped)
        val folded = TranscriptFolding.fold(truncated, PRIOR_CONTEXT_MAX_CHARS)
        val repaired = ToolPairRepair.repair(folded)
        return repaired.takeIf { TranscriptTruncation.estimateChars(it) <= PRIOR_CONTEXT_MAX_CHARS }
    }
}
