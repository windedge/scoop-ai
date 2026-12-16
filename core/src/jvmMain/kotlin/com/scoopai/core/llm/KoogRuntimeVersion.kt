package com.scoopai.core.llm

import ai.koog.prompt.message.Message

/**
 * Reads Koog's `Implementation-Version` from the jar that provides the
 * `ai.koog.prompt.message` package; null when the artifact metadata is missing
 * (a fat jar that dropped the attribute).
 */
internal actual fun detectKoogRuntimeVersion(): String? =
    Message::class.java.`package`?.implementationVersion
