package com.scoopai.core.transcript

import ai.koog.prompt.Prompt
import ai.koog.prompt.message.Message
import ai.koog.serialization.JSONSerializer
import ai.koog.serialization.kotlinx.KotlinxSerializer
import ai.koog.serialization.typeToken
import com.scoopai.core.llm.KoogCompat
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Wire format of a run transcript: one JSON line whose `messages` array is the
 * Koog-serialized `List<Message>`, plus diagnostic stamps. The string is opaque
 * to the host: it stores it and hands it back verbatim on the next session.
 *
 * The stamps are diagnostics, not gates: [SCHEMA_VERSION] is the only hard
 * check, because the envelope layout is ours to version while the Koog version
 * and the engine version only explain where a payload came from. Koog's
 * `Message` layout is version sensitive (see the transcript entry in
 * [KoogCompat]), but rejecting on the version stamp would silently drop usable
 * history right after a Koog bump, so a stamp mismatch is reported by
 * [decodeDiagnostic] instead.
 *
 * Decoding is fail-open by contract: any defect yields null and the caller falls
 * back to the current no-history behaviour.
 */
object RunTranscriptCodec {

    /** Envelope version; bump when the field layout changes. */
    const val SCHEMA_VERSION: Int = 1

    /** Engine version stamp; diagnostics only, [SCHEMA_VERSION] gates decoding. */
    const val ENGINE_VERSION: String = "0.1.26"

    /** Placeholder stamped when the runtime does not expose the Koog version. */
    const val UNKNOWN_KOOG_STAMP: String = "unknown"

    /**
     * Koog version whose `Message` layout the `messages` array uses. Detected
     * from the loaded Koog artifacts instead of being hardcoded, so a Koog bump
     * cannot leave a stale stamp behind; [UNKNOWN_KOOG_STAMP] when the platform
     * hides the jar manifest (for example a repackaged fat jar).
     */
    val koogStamp: String = KoogCompat.koogRuntimeVersion ?: UNKNOWN_KOOG_STAMP

    private val messagesToken = typeToken<List<Message>>()
    private val envelopeJson = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Envelope(
        val schema: Int? = null,
        val engine: String? = null,
        val koog: String? = null,
        val messages: JsonElement? = null,
    )

    /**
     * Encodes the transcript of [prompt]. System messages are dropped here as
     * well as in the trimmer: the system prompt belongs to the run that wrote it,
     * and replaying a stale one would fight the fresh one on the next session.
     */
    fun encode(prompt: Prompt, serializer: JSONSerializer = KotlinxSerializer()): String =
        encode(prompt.messages, serializer)

    fun encode(messages: List<Message>, serializer: JSONSerializer = KotlinxSerializer()): String =
        encodeWithStamps(messages, serializer, ENGINE_VERSION, koogStamp)

    internal fun encodeWithStamps(
        messages: List<Message>,
        serializer: JSONSerializer,
        engine: String,
        koog: String,
    ): String {
        val injectable = messages.filterNot { it is Message.System }
        val body = serializer.encodeToString(injectable, messagesToken)
        return buildString {
            append("{\"schema\":")
            append(SCHEMA_VERSION)
            append(",\"engine\":")
            append(JsonPrimitive(engine).toString())
            append(",\"koog\":")
            append(JsonPrimitive(koog).toString())
            append(",\"messages\":")
            append(body)
            append("}")
        }
    }

    /** Decodes an envelope produced by [encode]; null means "no usable history". */
    fun decode(raw: String, serializer: JSONSerializer = KotlinxSerializer()): List<Message>? =
        when (val outcome = decodeOutcome(raw, serializer)) {
            is DecodeOutcome.Decoded -> outcome.messages
            is DecodeOutcome.Rejected -> null
        }

    /**
     * Why a stored payload is unusable, or a notice about a payload written by
     * another Koog version; null when the payload decodes cleanly against the
     * current runtime. This never changes [decode]'s answer, it only gives the
     * caller something actionable to log instead of failing silently.
     */
    internal fun decodeDiagnostic(raw: String, serializer: JSONSerializer = KotlinxSerializer()): String? =
        when (val outcome = decodeOutcome(raw, serializer)) {
            is DecodeOutcome.Decoded -> outcome.notice
            is DecodeOutcome.Rejected -> outcome.reason
        }

    internal sealed interface DecodeOutcome {
        data class Decoded(val messages: List<Message>, val notice: String?) : DecodeOutcome
        data class Rejected(val reason: String) : DecodeOutcome
    }

    internal fun decodeOutcome(raw: String, serializer: JSONSerializer): DecodeOutcome {
        val envelope = try {
            envelopeJson.decodeFromString(Envelope.serializer(), raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DecodeOutcome.Rejected("payload is not a transcript envelope (${e.message})")
        }
        val stamps = "schema=${envelope.schema} engine=${envelope.engine} koog=${envelope.koog}"
        if (envelope.schema != SCHEMA_VERSION) {
            return DecodeOutcome.Rejected("envelope schema mismatch: saw $stamps, expected schema=$SCHEMA_VERSION")
        }
        val body = envelope.messages ?: return DecodeOutcome.Rejected("envelope carries no messages: $stamps")
        // Explicit type: an unconstrained generic call inside try/catch infers Nothing.
        val messages: List<Message> = try {
            serializer.decodeFromString(body.toString(), messagesToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DecodeOutcome.Rejected("messages could not be deserialized ($stamps): ${e.message}")
        }
        val notice = if (envelope.koog != null && envelope.koog != koogStamp) {
            "snapshot was written by koog=${envelope.koog}, runtime is koog=$koogStamp; Message layout may differ"
        } else {
            null
        }
        return DecodeOutcome.Decoded(messages, notice)
    }
}
