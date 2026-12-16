package com.scoopai.core.transcript

import ai.koog.agents.core.agent.context.AIAgentContext
import ai.koog.agents.core.feature.handler.llm.LLMCallEventContext
import ai.koog.prompt.Prompt

/**
 * Latest-snapshot accumulator for one agent run.
 *
 * Every [onPrompt] overwrites the snapshot instead of appending: Koog hands out
 * the complete message list on each hook (see `LLMCallEventContext.prompt`), so
 * appending would duplicate every earlier round. Reading [latest] does not take
 * a lock, which is what keeps the snapshot available on the cancellation path.
 *
 * Both reads are version-sensitive Koog internals; the transcript entry in
 * [com.scoopai.core.llm.KoogCompat] records what they depend on in 1.1.1 and
 * when this class can be retired.
 */
internal class RunTranscript {

    var latest: Prompt? = null
        private set

    /** Overwrites the snapshot with the prompt of an in-flight LLM call. */
    fun onPrompt(ctx: LLMCallEventContext) {
        latest = ctx.prompt
    }

    /**
     * Overwrites the snapshot with the committed session prompt, which adds the
     * last assistant reply and the finalize tool result that the last LLM call
     * hook could not see yet. Only call from a non-cancelled coroutine: the read
     * session takes a cancellable mutex, so a cancelled coroutine throws.
     */
    suspend fun captureFinalSnapshot(context: AIAgentContext) {
        latest = context.llm.readSession { prompt }
    }
}
