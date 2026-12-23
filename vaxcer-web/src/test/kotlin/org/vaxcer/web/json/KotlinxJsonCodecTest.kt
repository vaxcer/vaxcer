package org.vaxcer.web.json

import org.vaxcer.web.error.BindingException
import kotlinx.serialization.Contextual
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.modules.SerializersModule
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import kotlin.reflect.typeOf
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class KotlinxJsonCodecTest {
    @Serializable
    data class Group<T>(val name: T, val enabled: Boolean = true)

    @Serializable
    data class Box<T : Any>(val value: T)

    @Serializable
    data class Ranked<T : Comparable<T>>(val value: T)

    @Serializable
    data class Wrapped(val member: Group<String>)

    @Serializable
    data class Node(val next: Node? = null, val value: JsonElement)

    @Serializable
    data class Envelope(@Contextual val body: Any)

    @Serializable
    data class Event(@Contextual val at: Instant)

    @Serializable
    data class Count(val value: Int) {
        init {
            require(value >= 0)
        }
    }

    enum class State { ACTIVE }

    class Unannotated(val secret: String)

    private val codec = KotlinxJsonCodec()

    @Test
    fun `contextual properties use dynamic JSON unless the application supplies a serializer`() {
        val type = typeOf<Envelope>()
        val envelope = Envelope(mapOf("items" to listOf(1, null)))
        assertEquals(envelope, codec.read(codec.write(envelope, type), type))
        assertFailsWith<SerializationException> { codec.write(Envelope(Any()), type) }

        val custom = KotlinxJsonCodec(Json {
            serializersModule = SerializersModule { contextual(Any::class) { Long.serializer() } }
        })
        val number = Envelope(42L)
        assertEquals(number, custom.read(custom.write(number, type), type))
        val keyed = typeOf<Map<Any, Int>>()
        assertEquals(mapOf(2L to 1), custom.read("""{"2":1}""".encodeToByteArray(), keyed))
    }

    @Test
    fun `generic nullability applies to list elements and nested constructor parameters`() {
        val list = "[null]".encodeToByteArray()
        assertEquals(listOf(null), codec.read(list, typeOf<List<String?>>()))
        val invalidItem = assertFailsWith<BindingException> { codec.read(list, typeOf<List<String>>()) }
        assertContains(invalidItem.reason.orEmpty(), "[0]")

        val nested = """{"member":{"name":null}}""".encodeToByteArray()
        val invalidField = assertFailsWith<BindingException> { codec.read(nested, typeOf<Wrapped>()) }
        assertContains(invalidField.reason.orEmpty(), "member.name")
        val type = typeOf<Group<String?>>()
        val group = codec.read("""{"name":null,"extra":2}""".encodeToByteArray(), type)
        assertEquals(Group<String?>(null), group)
        assertEquals("""{"name":null,"enabled":true}""", codec.write(group, type).decodeToString())
    }

    @Test
    fun `each codec uses its own JSON settings`() {
        val strict = KotlinxJsonCodec(Json)
        val type = typeOf<Group<String>>()
        assertFailsWith<BindingException> { strict.read("""{"name":"Ada","extra":2}""".encodeToByteArray(), type) }
        assertEquals("""{"name":"Ada"}""", strict.write(Group("Ada"), type).decodeToString())
    }

    @Test
    fun `a missing serializer is an application error and never exposes unannotated properties`() {
        assertFailsWith<SerializationException> { codec.write(Unannotated("private")) }
        assertFailsWith<SerializationException> { codec.read("{}".encodeToByteArray(), typeOf<Unannotated>()) }
    }

    @Test
    fun `an unregistered contextual serializer is an application error`() {
        val body = """{"at":"2026-01-01T00:00:00Z"}""".encodeToByteArray()
        assertFailsWith<SerializationException> { codec.read(body, typeOf<Event>()) }
    }

    @Test
    fun `invalid enum values and constructor arguments are binding errors`() {
        assertFailsWith<BindingException> { codec.read("\"unknown\"".encodeToByteArray(), typeOf<State>()) }
        assertFailsWith<BindingException> { codec.read("""{"value":-1}""".encodeToByteArray(), typeOf<Count>()) }
    }

    @Test
    fun `invalid enums report the decoder path without exposing input values or map keys`() {
        val nested = assertFailsWith<BindingException> {
            codec.read("""[{"name":"unknown' at path $.private"}]""".encodeToByteArray(), typeOf<List<Group<State>>>())
        }
        assertEquals("Missing or invalid value at '[0].name' in JSON body", nested.reason)
        val mapped = assertFailsWith<BindingException> {
            codec.read("""{"key' at path $.private":"unknown"}""".encodeToByteArray(), typeOf<Map<String, State>>())
        }
        assertEquals("Invalid JSON body", mapped.reason)
    }

    @Test
    fun `missing fields include the parent property and list index without exposing map keys`() {
        val nested = assertFailsWith<BindingException> {
            codec.read("""[{"member":{}}]""".encodeToByteArray(), typeOf<List<Wrapped>>())
        }
        assertEquals("Missing or invalid value at '[0].member.name' in JSON body", nested.reason)
        val mapped = assertFailsWith<BindingException> {
            codec.read("""{"private":{}}""".encodeToByteArray(), typeOf<Map<String, Group<String>>>())
        }
        assertEquals("Missing or invalid value at 'name' in JSON body", mapped.reason)
    }

    @Test
    fun `binding errors report a property without echoing the body`() {
        val error = assertFailsWith<BindingException> {
            codec.read("""{"name":"private","enabled":"invalid"}""".encodeToByteArray(), typeOf<Group<String>>())
        }
        assertContains(error.reason.orEmpty(), "enabled")
        assertFalse("private" in error.reason.orEmpty())
        assertFailsWith<BindingException> { codec.read("""{"key":invalid}""".encodeToByteArray(), typeOf<JsonElement>()) }
    }

    @Test
    fun `the decoder ignores a single UTF-8 BOM only at the start of the document`() {
        val type = typeOf<Group<String>>()
        val body = "\uFEFF{\"name\":\"\uFEFFAda\"}"
        assertEquals(Group("\uFEFFAda"), codec.read(body.encodeToByteArray(), type))
        assertFailsWith<BindingException> { codec.read(("\uFEFF" + body).encodeToByteArray(), type) }
    }

    @Test
    fun `UTF-8 decoding preserves a literal replacement character and rejects malformed bytes`() {
        val text = "café \uFFFD"
        assertEquals(text, codec.read(codec.write(text), typeOf<String>()))
        assertFailsWith<BindingException> { codec.read(byteArrayOf(34, -1, 34), typeOf<String>()) }
        assertFailsWith<BindingException> { codec.read(byteArrayOf(34, -30, -126, 34), typeOf<String>()) }
    }

    @Test
    fun `strict JSON validates ignored values and preserves quoted text`() {
        val type = typeOf<Group<String>>()
        val group = Group("Ada \"invalid\" \\")
        val input = """{"name":"Ada \"invalid\" \\","extra":[null,true,false,1.2e-3,"invalid"]}"""
        assertEquals(group, codec.read(input.encodeToByteArray(), type))
        val invalid = listOf(
            "invalid", "01", "1e+", "[false,{\"nested\":invalid}]", "invalid,\"extra\":0",
            "[1 2]", "[1,]", "{\"x\":}", "{true:1}", "0 \"missingComma\":1", "\"raw\nnewline\"", "\"\\q\"",
        )
        for (extra in invalid) {
            val bytes = """{"name":"Ada","extra":$extra}""".encodeToByteArray()
            assertFailsWith<BindingException>(extra) { codec.read(bytes, type) }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `syntax validation follows the configured JSON extensions`() {
        val type = typeOf<Group<String>>()
        val custom = KotlinxJsonCodec(Json {
            ignoreUnknownKeys = true
            allowComments = true
            allowSpecialFloatingPointValues = true
            allowTrailingComma = true
            maxNestingDepth = 2
        })
        val commented = """{"name":/* invalid */"Ada","extra":[NaN,],}// invalid"""
        assertEquals(Group("Ada"), custom.read(commented.encodeToByteArray(), type))
        assertFailsWith<BindingException> {
            custom.read("""{"name":"Ada","extra":[[]]}""".encodeToByteArray(), type)
        }
        val lenient = KotlinxJsonCodec(Json { isLenient = true })
        assertEquals(Group("Ada"), lenient.read("{name:Ada}".encodeToByteArray(), type))
    }

    @Test
    fun `lenient JSON requires separators even in ignored fields`() {
        val lenient = KotlinxJsonCodec(Json {
            isLenient = true
            ignoreUnknownKeys = true
        })
        val type = typeOf<Group<String>>()
        val valid = "{name:Ada,extra:[one,{path:/example}]}"
        assertEquals(Group("Ada"), lenient.read(valid.encodeToByteArray(), type))
        for (invalid in listOf("[1 2]", "{foo:one bar:two}", "[one,,two]", "{foo:}")) {
            val bytes = """{"name":"Ada","extra":$invalid}""".encodeToByteArray()
            assertFailsWith<BindingException>(invalid) { lenient.read(bytes, type) }
        }
    }

    @Test
    fun `lenient dynamic JSON accepts unquoted strings in nested objects and arrays`() {
        val input = "{name:Ada,items:[Grace,{name:Lin},2,true]}".encodeToByteArray()
        val type = typeOf<Map<String, Any?>>()
        val lenient = KotlinxJsonCodec(Json { isLenient = true })
        val expected = mapOf("name" to "Ada", "items" to listOf("Grace", mapOf("name" to "Lin"), 2, true))
        assertEquals(expected, lenient.read(input, type))
        assertFailsWith<BindingException> { codec.read(input, type) }
    }

    @Test
    fun `dynamic JSON accepts special floating-point values only when enabled`() {
        val custom = KotlinxJsonCodec(Json { allowSpecialFloatingPointValues = true })
        val type = typeOf<Map<String, Any?>>()
        val values = mapOf("items" to listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, "NaN"))
        val bytes = custom.write(values, type)
        assertEquals(values, custom.read(bytes, type))
        assertEquals(values, custom.read(bytes, typeOf<Any>()))
        assertFailsWith<BindingException> { codec.read(bytes, type) }
        val lenient = KotlinxJsonCodec(Json { isLenient = true })
        assertFailsWith<BindingException> { lenient.read(bytes, type) }
    }

    @Test
    fun `strict JSON checks literals in collections and recursive DTOs`() {
        assertFailsWith<BindingException> { codec.read("[invalid]".encodeToByteArray(), typeOf<List<JsonElement>>()) }
        val invalid = """{"next":{"value":invalid},"value":1}""".encodeToByteArray()
        assertFailsWith<BindingException> { codec.read(invalid, typeOf<Node>()) }
        val node = Node(value = Json.parseToJsonElement("""{"key":true}"""))
        assertEquals(node, codec.read(codec.write(node), typeOf<Node>()))
    }

    @Test
    fun `a star projection preserves a non-null upper bound`() {
        val type = typeOf<Box<*>>()
        assertEquals(Box(1), codec.read("""{"value":1}""".encodeToByteArray(), type))
        assertFailsWith<BindingException> { codec.read("""{"value":null}""".encodeToByteArray(), type) }
    }

    @Test
    fun `a recursive upper bound requires an explicit type argument`() {
        val body = """{"value":1}""".encodeToByteArray()
        assertFailsWith<SerializationException> { codec.read(body, typeOf<Ranked<*>>()) }
        assertEquals(Ranked(1), codec.read(body, typeOf<Ranked<Int>>()))
    }

    @Test
    fun `star projections read dynamic values without losing surrounding nullability`() {
        val input = """{"items":[1,null,{"ok":true}],"other":null}""".encodeToByteArray()
        val expected = mapOf("items" to listOf(1, null, mapOf("ok" to true)), "other" to null)
        assertEquals(expected, codec.read(input, typeOf<Map<String, *>>()))
        assertEquals(expected, codec.read(input, typeOf<Map<String, List<*>?>>()))
        assertFailsWith<BindingException> { codec.read(input, typeOf<Map<String, List<*>>>()) }
        assertFailsWith<BindingException> { codec.read("[null]".encodeToByteArray(), typeOf<List<Map<String, *>>>()) }
    }

    @Test
    fun `erased arguments and nested star projections encode their runtime values`() {
        val group = Group(listOf("a", null))
        assertEquals("""{"name":["a",null],"enabled":true}""", codec.write(group).decodeToString())
        assertEquals("""{"value":1}""", codec.write(Ranked(1), typeOf<Ranked<*>>()).decodeToString())
        assertEquals("""{"a":1}""", codec.write(mapOf("a" to 1), typeOf<Map<*, *>>()).decodeToString())
        assertEquals("""{"2":1}""", codec.write(mapOf(2 to 1), typeOf<Map<Any, *>>()).decodeToString())
        assertEquals("[[1]]", codec.write(listOf(listOf(1)), typeOf<Iterable<List<*>>>()).decodeToString())
        val type = typeOf<Map<String, List<*>>>()
        assertEquals("""{"items":[1,"a",null]}""", codec.write(mapOf("items" to listOf(1, "a", null)), type).decodeToString())
    }

    @Test
    fun `a dynamic key becomes a JSON property name without changing its value`() {
        val type = typeOf<Map<Any, Int>>()
        val bytes = codec.write(mapOf(2 to 1), type)
        assertEquals("""{"2":1}""", bytes.decodeToString())
        assertEquals(mapOf("2" to 1), codec.read(bytes, type))
    }

    @Test
    fun `JSON trees retain numeric literals at the root and inside a DTO`() {
        val text = """{"n":123456789012345678901,"items":[0.12345678901234567890,"1e4",null]}"""
        val tree = codec.read(text.encodeToByteArray(), typeOf<JsonObject>()) as JsonObject
        assertEquals(text, codec.write(tree, typeOf<JsonObject>()).decodeToString())
        assertEquals(text, codec.write(tree).decodeToString())
        val group = Group<JsonElement>(tree)
        val expected = """{"name":$text,"enabled":true}"""
        assertEquals(expected, codec.write(group, typeOf<Group<JsonElement>>()).decodeToString())
        assertEquals(expected, codec.write(group).decodeToString())
        assertEquals("[$expected]", codec.write(listOf(group), typeOf<List<Group<JsonElement>>>()).decodeToString())
        assertEquals(expected, codec.write(group, typeOf<Group<JsonElement>?>()).decodeToString())
        assertEquals("[$expected,null]", codec.write(listOf(group, null), typeOf<List<Group<JsonElement>?>>()).decodeToString())
        assertEquals("[$text]", codec.write(listOf(tree), typeOf<Iterable<JsonObject>>()).decodeToString())
        assertEquals("[$expected]", codec.write(sequenceOf(group), typeOf<Sequence<Group<JsonElement>>>()).decodeToString())
    }

    @Test
    fun `dynamic JSON limits numeric literals before arbitrary precision conversion`() {
        val number = "9".repeat(1_000)
        assertEquals(number.toBigInteger(), codec.read(number.encodeToByteArray(), Any::class.java))
        assertFailsWith<BindingException> { codec.read("${number}0".encodeToByteArray(), Any::class.java) }
        val type = typeOf<Map<String, Any?>>()
        assertFailsWith<BindingException> { codec.read("""{"value":0.$number}""".encodeToByteArray(), type) }
        assertEquals("${number}0", codec.read("\"${number}0\"".encodeToByteArray(), typeOf<Any>()))
    }

    @Test
    fun `dynamic decimals limit the scale after applying the exponent`() {
        val values = listOf(BigDecimal("1e1000"), BigDecimal("1.0e-999"))
        val input = "[1e1000,1.0e-999]".encodeToByteArray()
        assertEquals(values, codec.read(input, Any::class.java))
        for (literal in listOf("1e1001", "1.0e-1000", "1e-99999999")) {
            val body = """{"amount":$literal}""".encodeToByteArray()
            assertFailsWith<BindingException> { codec.read(body, typeOf<Map<String, Any?>>()) }
        }
    }

    @Test
    fun `dynamic JSON consumes each sequence once even inside a map`() {
        fun items() = sequenceOf(1, null, 2).constrainOnce()
        assertEquals("[1,null,2]", codec.write(items()).decodeToString())
        val bytes = codec.write(mapOf("items" to items()), typeOf<Map<String, Any?>>())
        assertEquals("""{"items":[1,null,2]}""", bytes.decodeToString())
    }

    @Test
    fun `dynamic JSON values preserve nested nulls and decimal precision`() {
        val values = mapOf("amount" to BigDecimal("12345678901234567890.1234"), "items" to listOf(null, true, 1, "1"))
        val bytes = codec.write(values)
        assertEquals(values, codec.read(bytes, Any::class.java))
        val type = typeOf<Map<String, Any?>>()
        assertEquals(values, codec.read(codec.write(values, type), type))
    }
}
