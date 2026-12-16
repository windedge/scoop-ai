package com.scoopai.core.transcript

import ai.koog.prompt.Prompt
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import ai.koog.prompt.message.ResponseMetaInfo
import ai.koog.serialization.kotlinx.KotlinxSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Round-trip and fail-open contract of [RunTranscriptCodec]: the host stores an
 * opaque one-line JSON string and the engine must never fail a session on it.
 */
@OptIn(ExperimentalTime::class)
class RunTranscriptCodecTest {

    private val serializer = KotlinxSerializer()
    private val time = Clock.System.now()

    private fun requestMeta() = RequestMetaInfo(time)

    private fun sampleMessages(): List<Message> = listOf(
        Message.System("engine system prompt", metaInfo = requestMeta()),
        Message.User("research the repository", metaInfo = requestMeta()),
        Message.Assistant(
            parts = listOf(
                MessagePart.Text("fetching release assets"),
                MessagePart.Tool.Call(id = "call-1", tool = "fetchLatestRelease", args = """{"owner":"sharkdp"}"""),
            ),
            metaInfo = ResponseMetaInfo(time),
        ),
        Message.User(
            parts = listOf(
                MessagePart.Tool.Result(id = "call-1", tool = "fetchLatestRelease", output = """{"tag":"v10.2.0"}"""),
            ),
            metaInfo = requestMeta(),
        ),
        Message.Assistant(parts = listOf(MessagePart.Text("done")), metaInfo = ResponseMetaInfo(time)),
    )

    @Test
    fun `round trip preserves every non-system message part`() {
        val messages = sampleMessages()

        val encoded = RunTranscriptCodec.encode(Prompt(messages, "chat"), serializer)
        val decoded = RunTranscriptCodec.decode(encoded, serializer)

        assertEquals(messages.filterNot { it is Message.System }, decoded)
    }

    @Test
    fun `export never carries a system message`() {
        val messages = listOf(
            Message.System("engine system prompt", metaInfo = requestMeta()),
            Message.User("task", metaInfo = requestMeta()),
        )

        val decoded = RunTranscriptCodec.decode(RunTranscriptCodec.encode(messages, serializer), serializer)

        assertNotNull(decoded)
        assertTrue(decoded.none { it is Message.System }, "system message leaked into the export: $decoded")
    }

    @Test
    fun `encoded envelope is a single line with schema engine and koog stamps`() {
        val encoded = RunTranscriptCodec.encode(Prompt(sampleMessages(), "chat"), serializer)

        assertFalse(encoded.contains("\n"), "transcript must stay on one line, got: $encoded")
        assertTrue(encoded.startsWith("{"), "envelope must be a JSON object, got: $encoded")
        assertTrue(encoded.contains("\"schema\":${RunTranscriptCodec.SCHEMA_VERSION}"), encoded)
        assertTrue(encoded.contains("\"engine\":\""), encoded)
        assertTrue(encoded.contains("\"koog\":\""), encoded)
        assertTrue(encoded.contains("\"messages\":["), encoded)
    }

    @Test
    fun `koog stamp comes from the runtime instead of a hardcoded version`() {
        val stamp = RunTranscriptCodec.koogStamp

        assertTrue(stamp.isNotBlank(), "the koog stamp must never be blank")
        assertTrue(
            stamp == "unknown" || Regex("""^\d+\.\d+\.\d+""").containsMatchIn(stamp),
            "the koog stamp must be a detected version or the unknown marker, got: $stamp",
        )
    }

    @Test
    fun `decode returns null for a corrupt payload`() {
        assertNull(RunTranscriptCodec.decode("not json at all", serializer))
        assertNull(RunTranscriptCodec.decode("", serializer))
        assertNull(RunTranscriptCodec.decode("""{"schema":1}""", serializer))
        assertNull(RunTranscriptCodec.decode("""{"schema":1,"messages":42}""", serializer))
        // Valid JSON array, but the elements are not Koog messages.
        assertNull(
            RunTranscriptCodec.decode("""{"schema":1,"messages":[1,2,3]}""", serializer)
        )
    }

    @Test
    fun `decode returns null when the schema does not match`() {
        val messages = """[{"type":"user"}]"""

        assertNull(
            RunTranscriptCodec.decode("""{"schema":2,"messages":$messages}""", serializer)
        )
    }

    @Test
    fun `decode tolerates a koog stamp that does not match`() {
        val encoded = RunTranscriptCodec.encode(Prompt(sampleMessages(), "chat"), serializer)
        val otherKoog = encoded.replace("\"koog\":\"${RunTranscriptCodec.koogStamp}\"", "\"koog\":\"0.0.0\"")

        assertEquals(
            sampleMessages().filterNot { it is Message.System },
            RunTranscriptCodec.decode(otherKoog, serializer),
        )
    }

    @Test
    fun `the envelope is valid json even with odd stamps`() {
        val oddEngine = "engine\"quoted\\slash\nline\u0001"
        val oddKoog = "koog\"quoted\\slash\nline\u0001"
        val encoded = RunTranscriptCodec.encodeWithStamps(sampleMessages(), serializer, oddEngine, oddKoog)

        val parsed = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(oddEngine, parsed["engine"]?.jsonPrimitive?.content)
        assertEquals(oddKoog, parsed["koog"]?.jsonPrimitive?.content)
        assertEquals(
            sampleMessages().filterNot { it is Message.System },
            RunTranscriptCodec.decode(encoded, serializer),
        )
        val diagnostic = RunTranscriptCodec.decodeDiagnostic(encoded, serializer)
        assertNotNull(diagnostic)
        assertTrue(diagnostic.contains("koog"), diagnostic)
    }

    @Test
    fun `engine version mismatch still decodes`() {
        val encoded = RunTranscriptCodec.encode(Prompt(sampleMessages(), "chat"), serializer)
        val otherEngine = encoded.replace("\"engine\":\"${RunTranscriptCodec.ENGINE_VERSION}\"", "\"engine\":\"0.0.1\"")

        assertEquals(sampleMessages().filterNot { it is Message.System }, RunTranscriptCodec.decode(otherEngine, serializer))
    }

    @Test
    fun `diagnostic of a usable payload is null`() {
        val encoded = RunTranscriptCodec.encode(Prompt(sampleMessages(), "chat"), serializer)

        assertNull(RunTranscriptCodec.decodeDiagnostic(encoded, serializer))
    }

    @Test
    fun `diagnostic names the schema mismatch and the stamps it saw`() {
        val diagnostic = RunTranscriptCodec.decodeDiagnostic(
            """{"schema":2,"engine":"0.1.26","koog":"0.0.1","messages":[]}""",
            serializer,
        )

        assertNotNull(diagnostic)
        assertTrue(diagnostic.contains("schema"), diagnostic)
        assertTrue(diagnostic.contains("2"), diagnostic)
        assertTrue(diagnostic.contains("0.0.1"), "the diagnostic must report the koog stamp it saw: $diagnostic")
    }

    @Test
    fun `diagnostic flags a foreign koog stamp on an otherwise usable payload`() {
        val encoded = RunTranscriptCodec.encode(Prompt(sampleMessages(), "chat"), serializer)
        val otherKoog = encoded.replace("\"koog\":\"${RunTranscriptCodec.koogStamp}\"", "\"koog\":\"0.0.1\"")

        val diagnostic = RunTranscriptCodec.decodeDiagnostic(otherKoog, serializer)

        assertNotNull(diagnostic)
        assertTrue(diagnostic.contains("koog"), diagnostic)
        assertTrue(diagnostic.contains("0.0.1"), diagnostic)
    }

    @Test
    fun `diagnostic explains a payload that is not json at all`() {
        val diagnostic = RunTranscriptCodec.decodeDiagnostic("not json at all", serializer)

        assertNotNull(diagnostic)
        assertTrue(diagnostic.isNotBlank(), "a rejection must carry a reason")
    }
}
