package org.vaxcer.web.json

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonConfiguration
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.serializer
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID

// JSON object keys are strings even when their Kotlin type is unknown.
internal object JsonMapKey : KSerializer<Any?> {
    override val descriptor = String.serializer().descriptor
    override fun serialize(encoder: Encoder, value: Any?) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): String = decoder.decodeString()
}

/** GraphQL, health checks and OpenAPI exchange trees of plain values without a declared DTO. */
internal object JsonValueSerializer : KSerializer<Any> {
    override val descriptor = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): Any {
        val input = decoder as JsonDecoder
        return input.decodeJsonElement().toJsonValue(input.json.configuration)
            ?: throw SerializationException("Expected a non-null value")
    }

    override fun serialize(encoder: Encoder, value: Any) {
        val output = encoder as JsonEncoder
        output.encodeJsonElement(output.json.element(value))
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun Json.element(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value.exactNumbers()
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is BigInteger, is BigDecimal -> JsonUnquotedLiteral(value.toString())
        is Number -> JsonPrimitive(value)
        is Instant -> jdkScalar(value)
        is Duration -> jdkScalar(value)
        is UUID -> jdkScalar(value)
        // Iterating a single-segment path yields the same path again.
        is Path -> serializersModule.getContextual(Path::class)?.let { encodeToJsonElement(it, value) }
            ?: throw SerializationException("Register a serializer for java.nio.file.Path or convert the path to a string")
        is Map<*, *> -> buildJsonObject {
            for ((key, item) in value) put(key.toString(), element(item))
        }
        is Iterable<*> -> JsonArray(value.map { element(it) })
        is Sequence<*> -> element(value.asIterable())
        is Array<*> -> JsonArray(value.map { element(it) })
        else -> {
            val arguments = List(value.javaClass.typeParameters.size) { JsonValueSerializer.nullable }
            val serializer = serializersModule.serializer(value::class, arguments, false)
            if (serializer === JsonValueSerializer) throw SerializationException("Expected a concrete JSON value")
            encodeToJsonElement(serializer.withTreeNumbers(), value)
        }
    }

    private inline fun <reified T : Any> Json.jdkScalar(value: T): JsonElement =
        serializersModule.getContextual(T::class)?.let { encodeToJsonElement(it, value) } ?: JsonPrimitive(value.toString())
}

internal val jsonNumber = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

private const val MAX_DYNAMIC_NUMBER_LENGTH = 1_000
private const val MAX_DYNAMIC_SCALE = 1_000

internal fun JsonElement.toJsonValue(config: JsonConfiguration = Json.configuration): Any? = when (this) {
    JsonNull -> null
    is JsonObject -> mapValues { it.value.toJsonValue(config) }
    is JsonArray -> map { it.toJsonValue(config) }
    is JsonPrimitive -> when {
        isString -> content
        content == "true" -> true
        content == "false" -> false
        content == "NaN" || content == "Infinity" || content == "-Infinity" -> {
            if (!config.allowSpecialFloatingPointValues) throw SerializationException("Invalid JSON literal")
            content.toDouble()
        }
        !jsonNumber.matches(content) -> if (config.isLenient) content else throw SerializationException("Invalid JSON literal")
        content.length > MAX_DYNAMIC_NUMBER_LENGTH ->
            throw SerializationException("JSON number exceeds $MAX_DYNAMIC_NUMBER_LENGTH characters")
        else -> content.toIntOrNull() ?: content.toLongOrNull() ?: content.toBigIntegerOrNull()
            ?: content.toBigDecimal().also {
                // A short exponent can make rescaling or converting to an integer expensive.
                if (it.scale() !in -MAX_DYNAMIC_SCALE..MAX_DYNAMIC_SCALE) {
                    throw SerializationException("JSON number scale is outside the supported range")
                }
            }
    }
}
