package org.vaxcer.web.mvc

import org.vaxcer.core.json.defaultJson
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.http.MediaType
import org.vaxcer.web.http.baseType
import org.vaxcer.web.json.isConcrete
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.serializer
import kotlinx.serialization.serializerOrNull
import java.time.temporal.Temporal
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.isSubclassOf

/**
 * Encodes handler return values in a media type other than JSON. Register an implementation as a Vaxel.
 * Registered writers take precedence over the built-in ones. JSON always uses [org.vaxcer.web.json.JsonCodec].
 *
 * `String`, `ByteArray`, `Path`, and `File` values are sent without conversion and never reach a writer.
 */
public interface MessageBodyWriter {
    /** Media types without parameters. `application/xml` also matches types with the `+xml` suffix, such as `application/atom+xml`. */
    public val mediaTypes: List<String>

    /** Returns whether this writer can encode the declared [type]. Runs at startup for handlers with `@Produces`. */
    public fun supports(type: KType): Boolean = true

    /** Encodes [value]. [type] is the declared body type, including type arguments. Use UTF-8 by default for text. */
    public fun write(value: Any, type: KType, contentType: String): ByteArray
}

/**
 * Decodes request bodies in a media type other than JSON. Register an implementation as a Vaxel.
 * A reader applies only to handlers that list its media type in `@Consumes`. Registered readers take precedence over the built-in ones.
 */
public interface MessageBodyReader {
    /** Media types, matched by the rules in [MessageBodyWriter.mediaTypes]. */
    public val mediaTypes: List<String>

    /** Returns whether this reader can decode the declared parameter [type]. Runs at startup. */
    public fun supports(type: KType): Boolean = true

    /** Throws [org.vaxcer.web.error.BindingException] for malformed input. */
    public fun read(bytes: ByteArray, type: KType, contentType: String): Any?
}

/** Returns whether a list of supported media types covers [contentType], directly or through its structured suffix. */
internal fun List<String>.cover(contentType: String): Boolean {
    val type = baseType(contentType)
    val suffix = type.substringAfterLast('+', "")
    return type in this || (suffix.isNotEmpty() && "application/$suffix" in this)
}

/** Writes a scalar with `toString()`. Other objects have no defined text form. */
internal object TextBodyWriter : MessageBodyWriter {
    private val scalars = listOf(
        CharSequence::class, Number::class, Boolean::class, Char::class, Enum::class, UUID::class, Temporal::class,
    )

    override val mediaTypes: List<String> = listOf(MediaType.TEXT_PLAIN)

    override fun supports(type: KType): Boolean {
        val declared = type.classifier as? KClass<*> ?: return false
        return scalars.any { declared.isSubclassOf(it) }
    }

    override fun write(value: Any, type: KType, contentType: String): ByteArray = value.toString().toByteArray(Charsets.UTF_8)
}

internal class BuiltinBodyFormats(val json: Json = defaultJson()) {
    val writers: List<MessageBodyWriter> = buildList {
        add(TextBodyWriter)
        add(CsvBodyWriter().withJson(json))
        if (cborAvailable) add(CborBodyCodec(json.serializersModule))
    }
    val readers: List<MessageBodyReader> = writers.filterIsInstance<MessageBodyReader>()

    companion object {
        private val cborAvailable = try {
            Class.forName("kotlinx.serialization.cbor.Cbor", false, BuiltinBodyFormats::class.java.classLoader)
            true
        } catch (_: ClassNotFoundException) {
            false
        }

        fun missingModule(contentType: String): String? =
            if (baseType(contentType) == MediaType.APPLICATION_CBOR && !cborAvailable) "org.jetbrains.kotlinx:kotlinx-serialization-cbor" else null
    }
}

@OptIn(ExperimentalSerializationApi::class)
private class CborBodyCodec(module: SerializersModule) : MessageBodyReader, MessageBodyWriter {
    private val cbor = Cbor {
        serializersModule = module
        encodeDefaults = true
        ignoreUnknownKeys = true
        alwaysUseByteString = true
    }
    override val mediaTypes = listOf(MediaType.APPLICATION_CBOR)

    override fun supports(type: KType): Boolean = type.isConcrete() && cbor.serializersModule.serializerOrNull(type) != null

    override fun write(value: Any, type: KType, contentType: String): ByteArray =
        cbor.encodeToByteArray(cbor.serializersModule.serializer(type), value)

    override fun read(bytes: ByteArray, type: KType, contentType: String): Any? = try {
        cbor.decodeFromByteArray(cbor.serializersModule.serializer(type), bytes)
    } catch (e: IllegalArgumentException) {
        throw BindingException("Invalid CBOR in request body", e)
    }
}
