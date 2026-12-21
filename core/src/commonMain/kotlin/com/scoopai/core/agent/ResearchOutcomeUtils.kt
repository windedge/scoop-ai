package com.scoopai.core.agent

import kotlinx.serialization.json.Json

/** Shared Json instance for phase output parsing (lenient). */
internal val phaseJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

private const val NO_ASSETS_EXPLANATION_LIMIT = 220

private const val NO_ASSETS_ELLIPSIS = "..."

/** Returns the trimmed model noAssets explanation capped at [NO_ASSETS_EXPLANATION_LIMIT], or null when missing so the host renders its localized fallback. */
internal fun buildNoAssetsExplanation(research: ResearchOutput): String? {
    val userExplanation = research.user_explanation?.trim()
    if (userExplanation.isNullOrBlank()) return null
    return if (userExplanation.length > NO_ASSETS_EXPLANATION_LIMIT) {
        userExplanation.take(NO_ASSETS_EXPLANATION_LIMIT - NO_ASSETS_ELLIPSIS.length).trimEnd() + NO_ASSETS_ELLIPSIS
    } else {
        userExplanation
    }
}
