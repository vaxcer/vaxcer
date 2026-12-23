package org.vaxcer.web.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonValueSerializerTest {
    @Test
    fun `dynamic details encode JDK times and UUIDs as strings`() {
        val id = UUID.fromString("be11cafe-dead-4000-a001-0123456789ab")
        val details = mapOf("lastSync" to Instant.EPOCH, "duration" to Duration.ofSeconds(5), "ids" to listOf(id))
        val body = KotlinxJsonCodec().write(mapOf("details" to details))
        assertEquals(
            """{"details":{"lastSync":"1970-01-01T00:00:00Z","duration":"PT5S","ids":["$id"]}}""",
            body.decodeToString(),
        )
    }

    @Test
    fun `the application serializer takes precedence over the JDK string representation`() {
        val seconds = object : KSerializer<Instant> {
            override val descriptor = Long.serializer().descriptor
            override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeLong(value.epochSecond)
            override fun deserialize(decoder: Decoder): Instant = Instant.ofEpochSecond(decoder.decodeLong())
        }
        val json = Json { serializersModule = SerializersModule { contextual(Instant::class, seconds) } }
        assertEquals("""{"lastSync":0}""", KotlinxJsonCodec(json).write(mapOf("lastSync" to Instant.EPOCH)).decodeToString())
    }

    @Test
    fun `dynamic paths require a serializer and use it instead of iterating path segments`() {
        val details = mapOf("directory" to Path.of("private", "cache"))
        assertFailsWith<SerializationException> { KotlinxJsonCodec().write(details) }

        val fileName = object : KSerializer<Path> {
            override val descriptor = String.serializer().descriptor
            override fun serialize(encoder: Encoder, value: Path) = encoder.encodeString(value.fileName.toString())
            override fun deserialize(decoder: Decoder): Path = Path.of(decoder.decodeString())
        }
        val json = Json { serializersModule = SerializersModule { contextual(Path::class, fileName) } }
        assertEquals("""{"directory":"cache"}""", KotlinxJsonCodec(json).write(details).decodeToString())
    }
}
