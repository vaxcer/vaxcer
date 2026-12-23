package org.vaxcer.web.json

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.internal.AbstractCollectionSerializer
import kotlinx.serialization.internal.GeneratedSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

// JsonLiteralSerializer converts non-integer literals and integers above ULong.MAX_VALUE to Double.
@OptIn(ExperimentalSerializationApi::class)
internal fun JsonElement.exactNumbers(): JsonElement = when (this) {
    is JsonObject -> JsonObject(mapValues { it.value.exactNumbers() })
    is JsonArray -> JsonArray(map { it.exactNumbers() })
    is JsonPrimitive -> if (!isString && jsonNumber.matches(content)) JsonUnquotedLiteral(content) else this
}

// The built-in nullable wrapper delegates its non-null value to encodeSerializableValue.
private val nullableWrapper = String.serializer().nullable::class

// Only decorate stock serializers. Custom and polymorphic serializers need the original JSON encoder.
@OptIn(InternalSerializationApi::class)
internal fun <T> SerializationStrategy<T>.withTreeNumbers(): SerializationStrategy<T> =
    if (this is GeneratedSerializer<*> || this is AbstractCollectionSerializer<*, *, *> || this::class == nullableWrapper) {
        TreeWriter(this)
    } else this

private class TreeWriter<T>(private val writer: SerializationStrategy<T>) : SerializationStrategy<T> by writer {
    override fun serialize(encoder: Encoder, value: T) = writer.serialize(TreeEncoder(encoder), value)
}

private class TreeEncoder(private val encoder: Encoder) : Encoder by encoder {
    override fun <T> encodeSerializableValue(serializer: SerializationStrategy<T>, value: T) =
        encoder.encodeSerializableValue(serializer.withTreeNumbers(), value)

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder =
        TreeFields(encoder.beginStructure(descriptor))

    override fun beginCollection(descriptor: SerialDescriptor, collectionSize: Int): CompositeEncoder =
        TreeFields(encoder.beginCollection(descriptor, collectionSize))
}

private class TreeFields(private val fields: CompositeEncoder) : CompositeEncoder by fields {
    override fun <T> encodeSerializableElement(
        descriptor: SerialDescriptor, index: Int, serializer: SerializationStrategy<T>, value: T,
    ) = fields.encodeSerializableElement(descriptor, index, serializer.withTreeNumbers(), value.exactTree())

    @OptIn(ExperimentalSerializationApi::class)
    override fun <T : Any> encodeNullableSerializableElement(
        descriptor: SerialDescriptor, index: Int, serializer: SerializationStrategy<T>, value: T?,
    ) = fields.encodeNullableSerializableElement(descriptor, index, serializer.withTreeNumbers(), value.exactTree())
}

@Suppress("UNCHECKED_CAST")
internal fun <T> T.exactTree(): T = if (this is JsonElement) exactNumbers() as T else this
