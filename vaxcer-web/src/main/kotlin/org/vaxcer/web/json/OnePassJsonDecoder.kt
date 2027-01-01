package org.vaxcer.web.json

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.SealedSerializationApi
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.CompositeDecoder.Companion.DECODE_DONE
import kotlinx.serialization.encoding.CompositeDecoder.Companion.UNKNOWN_NAME
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.internal.AbstractPolymorphicSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonConfiguration
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.modules.SerializersModule

/**
 * Decodes strict JSON from UTF-8 bytes and checks the syntax in the same pass.
 *
 * It gives up on invalid input and on everything that it does not support. [KotlinxJsonCodec] then decodes the same bytes
 * with [JsonSyntax] and [Json], which also create the error messages. This class must only be correct when it succeeds.
 */
@OptIn(ExperimentalSerializationApi::class, InternalSerializationApi::class, SealedSerializationApi::class)
internal class OnePassJsonDecoder private constructor(
    override val json: Json,
    private val input: JsonInput,
    private val structure: SerialDescriptor?,
    private val depth: Int,
) : AbstractDecoder(), JsonDecoder {
    constructor(json: Json, input: JsonInput) : this(json, input, structure = null, depth = 0)

    private val isMap = structure?.kind == StructureKind.MAP
    private val isList = structure?.kind == StructureKind.LIST
    private val close = if (isList) ']' else '}'
    private var isFirst = true
    private var index = -1

    /** Finds absent properties. They are null if [JsonConfiguration.explicitNulls] is false. */
    private val seen = if (structure == null || json.configuration.explicitNulls) null else BooleanArray(structure.elementsCount)
    private var absentIndex = -1
    private var isAbsent = false

    override val serializersModule: SerializersModule get() = json.serializersModule

    override fun decodeJsonElement(): JsonElement = input.giveUp()

    override fun <T> decodeSerializableValue(deserializer: DeserializationStrategy<T>): T {
        if (deserializer is AbstractPolymorphicSerializer<*>) input.giveUp()
        try {
            return deserializer.deserialize(this)
        } catch (e: Throwable) {
            // A serializer can catch this exception and use its message. The message has no path here.
            input.fail()
            throw e
        }
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder {
        val kind = descriptor.kind
        if (kind !is StructureKind || kind == StructureKind.MAP && !descriptor.hasScalarKeys()) input.giveUp()
        if (depth >= json.configuration.maxNestingDepth) input.giveUp()
        input.open(if (kind == StructureKind.LIST) '[' else '{')
        // The JSON decoder counts a map and its current key as two levels.
        return OnePassJsonDecoder(json, input, descriptor, depth + if (kind == StructureKind.MAP) 2 else 1)
    }

    private fun SerialDescriptor.hasScalarKeys(): Boolean {
        var key = getElementDescriptor(0)
        while (key.isInline) key = key.getElementDescriptor(0)
        return key.kind is PrimitiveKind || key.kind == SerialKind.ENUM
    }

    override fun endStructure(descriptor: SerialDescriptor): Unit = input.expect(close)

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        // A serializer that catches exceptions in a loop must still reach the end of the loop.
        if (input.hasFailed) return DECODE_DONE
        if (!isList && !isMap) return propertyIndex(descriptor)
        val isMapValue = isMap && index and 1 == 0
        if (isMapValue) input.expect(':') else if (!hasNext()) return DECODE_DONE
        if (isMap && !isMapValue && !input.isAtString()) input.giveUp()
        input.expectValue()
        return ++index
    }

    private fun hasNext(): Boolean = input.hasNext(close, isFirst).also { isFirst = false }

    private fun propertyIndex(descriptor: SerialDescriptor): Int {
        while (hasNext()) {
            // Clients usually send properties in the order of their declaration.
            val next = index + 1
            val found = if (next < descriptor.elementsCount && input.skipKey(descriptor.getElementName(next))) next
            else descriptor.getElementIndex(input.key())
            input.expect(':')
            if (found != UNKNOWN_NAME) {
                seen?.set(found, true)
                index = found
                input.expectValue()
                return found
            }
            if (!json.configuration.ignoreUnknownKeys || descriptor.hasAlternativeNames()) input.giveUp()
            input.skipValue(depth, json.configuration.maxNestingDepth)
        }
        if (seen == null || structure == null) return DECODE_DONE
        while (++absentIndex < seen.size) {
            isAbsent = !seen[absentIndex] && !structure.isElementOptional(absentIndex) && structure.getElementDescriptor(absentIndex).isNullable
            if (isAbsent) return absentIndex
        }
        return DECODE_DONE
    }

    private fun SerialDescriptor.hasAlternativeNames(): Boolean =
        (0 until elementsCount).any { element -> getElementAnnotations(element).any { it is JsonNames } }

    override fun decodeNotNullMark(): Boolean = !isAbsent && !input.skipNull()

    override fun decodeInline(descriptor: SerialDescriptor): Decoder = if (descriptor in unsignedNumbers) input.giveUp() else this

    override fun decodeBoolean(): Boolean = input.boolean()

    override fun decodeByte(): Byte = input.integer(Byte.MAX_VALUE.toLong()).toByte()

    override fun decodeShort(): Short = input.integer(Short.MAX_VALUE.toLong()).toShort()

    override fun decodeInt(): Int = input.integer(Int.MAX_VALUE.toLong()).toInt()

    override fun decodeLong(): Long = input.integer(Long.MAX_VALUE)

    override fun decodeFloat(): Float = input.number().toFloat().also { if (!it.isFinite()) input.giveUp() }

    override fun decodeDouble(): Double = input.number().toDouble().also { if (!it.isFinite()) input.giveUp() }

    override fun decodeChar(): Char = input.string().singleOrNull() ?: input.giveUp()

    override fun decodeString(): String = input.string()

    override fun decodeEnum(enumDescriptor: SerialDescriptor): Int =
        enumDescriptor.getElementIndex(input.string()).also { if (it == UNKNOWN_NAME) input.giveUp() }

    companion object {
        private val unsignedNumbers = setOf(
            UByte.serializer().descriptor, UShort.serializer().descriptor, UInt.serializer().descriptor, ULong.serializer().descriptor,
        )

        /** Returns false for settings that change the value of strict JSON. Other extensions only make the decoder give up. */
        fun supports(configuration: JsonConfiguration): Boolean = configuration.run {
            !isLenient && !coerceInputValues && !decodeEnumsCaseInsensitive && namingStrategy == null
        }
    }
}
