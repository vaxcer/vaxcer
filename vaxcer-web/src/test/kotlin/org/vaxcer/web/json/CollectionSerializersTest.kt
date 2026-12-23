package org.vaxcer.web.json

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import org.junit.jupiter.api.Test
import org.vaxcer.web.error.BindingException
import kotlin.reflect.typeOf
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CollectionSerializersTest {
    @Serializable
    private sealed interface Pet

    @Serializable
    @SerialName("cat")
    private data class Cat(val name: String) : Pet

    @Test
    fun `iterables and sequences preserve polymorphic and nullable elements`() {
        val codec = KotlinxJsonCodec()
        val items = listOf(Cat("Coco"), null)
        val bytes = """[{"type":"cat","name":"Coco"},null]"""
        val iterable = typeOf<Iterable<Pet?>>()
        val sequence = typeOf<Sequence<Pet?>>()
        assertEquals(bytes, codec.write(Iterable { items.iterator() }, iterable).decodeToString())
        assertEquals(bytes, codec.write(items.asSequence().constrainOnce(), sequence).decodeToString())
        val body = bytes.encodeToByteArray()
        assertEquals(items, (codec.read(body, iterable) as Iterable<*>).toList())
        assertEquals(items, (codec.read(body, sequence) as Sequence<*>).toList())
        assertFailsWith<BindingException> { codec.read(body, typeOf<Sequence<Pet>>()) }
    }

    @Test
    fun `an application serializer takes precedence over the iterable adapter`() {
        val json = Json {
            serializersModule = SerializersModule { contextual(Iterable::class) { SetSerializer(String.serializer()) } }
        }
        val body = """["a","a"]""".encodeToByteArray()
        assertEquals(setOf("a"), KotlinxJsonCodec(json).read(body, typeOf<Iterable<String>>()))
    }
}
