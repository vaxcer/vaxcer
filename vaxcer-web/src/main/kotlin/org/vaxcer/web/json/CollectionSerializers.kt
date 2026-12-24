package org.vaxcer.web.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.encodeStructure
import kotlinx.serialization.modules.SerializersModuleBuilder

internal fun SerializersModuleBuilder.collectionSerializers() {
    contextual(Iterable::class) { IterableSerializer(it.firstOrNull() ?: JsonValueSerializer.nullable) }
    contextual(Sequence::class) { SequenceSerializer(it.firstOrNull() ?: JsonValueSerializer.nullable) }
}

private class IterableSerializer<T>(element: KSerializer<T>) : KSerializer<Iterable<T>> {
    private val list = ListSerializer(element)
    private val writer = element.withTreeNumbers()
    override val descriptor = list.descriptor

    override fun deserialize(decoder: Decoder): Iterable<T> = list.deserialize(decoder)

    // Counting a one-shot sequence would consume it before encoding.
    override fun serialize(encoder: Encoder, value: Iterable<T>) = encoder.encodeStructure(descriptor) {
        value.forEachIndexed { index, item -> encodeSerializableElement(descriptor, index, writer, item.exactTree()) }
    }
}

private class SequenceSerializer<T>(element: KSerializer<T>) : KSerializer<Sequence<T>> {
    private val iterable = IterableSerializer(element)
    override val descriptor = iterable.descriptor
    override fun deserialize(decoder: Decoder): Sequence<T> = iterable.deserialize(decoder).asSequence()
    override fun serialize(encoder: Encoder, value: Sequence<T>) = iterable.serialize(encoder, value.asIterable())
}
