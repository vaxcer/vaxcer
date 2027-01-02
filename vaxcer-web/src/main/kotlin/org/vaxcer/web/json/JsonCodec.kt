package org.vaxcer.web.json

import org.vaxcer.core.json.defaultJson
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.baseType
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecodingException
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.overwriteWith
import kotlinx.serialization.serializer
import kotlinx.serialization.serializerOrNull
import java.lang.reflect.Type
import java.nio.charset.CharacterCodingException
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.jvm.javaType
import kotlin.reflect.typeOf

/** Encodes and decodes JSON bodies. Register a [JsonCodec] Vaxel to replace [KotlinxJsonCodec]. */
public interface JsonCodec {
    /** Throws [BindingException] for malformed input. */
    public fun read(bytes: ByteArray, type: Type): Any?

    public fun write(value: Any?): ByteArray

    /** Override this method to retain Kotlin nullability, including inside collections. */
    public fun read(bytes: ByteArray, type: KType): Any? = read(bytes, type.javaType)

    /** The declared type supplies generic arguments and the base type of polymorphic values. */
    public fun write(value: Any?, type: KType): ByteArray = write(value)

    public companion object {
        public const val CONTENT_TYPE: String = "application/json"

        public fun isJson(contentType: String?): Boolean {
            if (contentType == null) return false
            val mime = baseType(contentType)
            return mime == "application/json" || mime.endsWith("+json")
        }
    }
}

internal fun KType.isConcrete(): Boolean =
    classifier is KClass<*> && arguments.all { it.type?.isConcrete() == true }

private fun KType.resolveArguments(forWrite: Boolean, stringKeys: Boolean): KType? {
    val raw = classifier as? KClass<*> ?: return null
    if (arguments.isEmpty()) return this
    val resolved = arguments.mapIndexed { index, argument ->
        val type = argument.type
        if (stringKeys && index == 0 && (type == null || type.classifier == Any::class) &&
            (raw == Map::class || raw == HashMap::class || raw == LinkedHashMap::class)
        ) return@mapIndexed KTypeProjection.invariant(typeOf<JsonMapKey>())
        if (type != null) {
            val nested = type.resolveArguments(forWrite, stringKeys)
                ?: if (forWrite) Any::class.createType(nullable = type.isMarkedNullable) else return null
            return@mapIndexed KTypeProjection(argument.variance, nested)
        }

        val bound = raw.typeParameters.getOrNull(index)?.upperBounds?.singleOrNull()
        if (bound == null || !bound.isConcrete()) {
            if (forWrite) return null
            throw SerializationException("Cannot resolve star projection in $this. Specify a concrete type for argument ${index + 1}.")
        }
        KTypeProjection.invariant(bound)
    }
    return if (resolved == arguments) this else raw.createType(resolved, isMarkedNullable, annotations)
}

/** Uses generated serializers for DTOs and the application's [Json] configuration. */
public class KotlinxJsonCodec(json: Json = defaultJson()) : JsonCodec {
    internal val applicationJson: Json = json
    internal val json: Json = Json(json) {
        serializersModule = SerializersModule {
            contextual(Any::class, JsonValueSerializer)
            contextual(JsonMapKey::class) { JsonMapKey }
            collectionSerializers()
        } overwriteWith serializersModule
    }
    private val stringKeys = !json.configuration.allowStructuredMapKeys && applicationJson.serializersModule.getContextual(Any::class) == null
    private val isOnePass = OnePassJsonDecoder.supports(json.configuration)
    private val serializers = ConcurrentHashMap<KType, TypeSerializer>()
    private val projectedWriters = ConcurrentHashMap<KType, KSerializer<Any?>>()

    private fun serializer(type: KType): TypeSerializer = serializers.computeIfAbsent(type) {
        val resolved = it.resolveArguments(forWrite = false, stringKeys)
            ?: throw SerializationException("Cannot resolve $it. Specify concrete type arguments.")
        TypeSerializer(json.serializersModule.serializer(resolved))
    }

    override fun read(bytes: ByteArray, type: Type): Any? = decode(bytes, json.serializersModule.serializer(type).nullable)

    override fun read(bytes: ByteArray, type: KType): Any? {
        val target = serializer(type)
        if (!isOnePass || target.misses >= MAX_MISSES) return decode(bytes, target.serializer)
        val input = JsonInput(bytes)
        try {
            val value = OnePassJsonDecoder(json, input).decodeSerializableValue(target.serializer)
            if (input.isComplete()) {
                if (target.misses > 0) target.misses = 0
                return value
            }
        } catch (_: Throwable) {
            // decode() decides the result. It reports invalid JSON before an error from a serializer or DTO.
        }
        // decode() throws for an invalid body, so only a valid body counts as a miss.
        return decode(bytes, target.serializer).also { target.misses++ }
    }

    override fun write(value: Any?): ByteArray = json.encodeToString(JsonValueSerializer.nullable, value).encodeToByteArray()

    override fun write(value: Any?, type: KType): ByteArray {
        val serializer = if (type.isConcrete()) serializer(type).serializer else projectedWriters.computeIfAbsent(type) {
            it.resolveArguments(forWrite = true, stringKeys)?.let { resolved -> json.serializersModule.serializerOrNull(resolved) }
                ?: JsonValueSerializer.nullable
        }
        return json.encodeToString(serializer.withTreeNumbers(), value.exactTree()).encodeToByteArray()
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decode(bytes: ByteArray, serializer: KSerializer<Any?>): Any? = try {
        // Only the replacement character can indicate malformed UTF-8. A strict decode allocates a full CharBuffer.
        val text = bytes.decodeToString().takeUnless { '\uFFFD' in it } ?: bytes.decodeToString(throwOnInvalidSequence = true)
        val input = text.removePrefix("\uFEFF")
        JsonSyntax(input, json.configuration).validate()
        json.decodeFromString(serializer, input)
    } catch (e: CharacterCodingException) {
        throw BindingException("Invalid UTF-8 in JSON body", e)
    } catch (e: IllegalArgumentException) {
        // Missing contextual serializers (500) and invalid enum values (400) both throw SerializationException.
        // On kotlinx.serialization upgrades, run KotlinxJsonCodecTest to check the serializerNotRegistered() text and path suffixes below.
        if (e is SerializationException && e.message?.startsWith("Serializer for class '") == true &&
            e.message?.substringBefore('\n')?.endsWith("' is not found.") == true
        ) throw e

        val path = when (e) {
            is JsonDecodingException -> e.path?.fieldPath()
            is MissingFieldException -> {
                // MissingFieldException has no path. StreamingJsonDecoder appends parent fields and list indices to the message.
                val parent = e.message?.substringAfter(" at path: $", "")?.fieldPath()
                e.missingFields.joinToString(", ") { if (parent.isNullOrEmpty()) it else "$parent.$it" }
            }
            // StreamingJsonDecoder appends the enum path after the value. A quote in the suffix can come from a map key.
            is SerializationException -> e.message
                ?.takeIf { " does not contain element with name '" in it }
                ?.substringAfterLast("' at path $", "")
                ?.takeUnless { '\'' in it }
                ?.fieldPath()
            else -> null
        }
        val reason = if (path.isNullOrEmpty()) "Invalid JSON body" else "Missing or invalid value at '$path' in JSON body"
        throw BindingException(reason, e)
    }

    // Map keys are supplied by the caller and can contain private values.
    private fun String.fieldPath(): String? = removePrefix("$").removePrefix(".").takeUnless { "['" in it }

    private class TypeSerializer(val serializer: KSerializer<Any?>) {
        /** Valid bodies in a row that [OnePassJsonDecoder] could not decode. Lost updates do no harm. */
        var misses = 0
    }

    private companion object {
        /** Stops the attempts for a type that always needs [decode], but not for a type that sometimes needs it. */
        const val MAX_MISSES = 32
    }
}
