package org.vaxcer.web.json

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Test
import org.vaxcer.core.json.defaultJson
import org.vaxcer.web.error.BindingException
import kotlin.reflect.typeOf
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

@OptIn(ExperimentalSerializationApi::class)
class OnePassJsonDecoderTest {
    enum class Color { RED, BLUE }

    @Serializable
    data class Item(val id: Int, val name: String? = "none", val note: String?)

    @Serializable
    data class Renamed(@JsonNames("old") val new: Int = 0)

    @Serializable
    data class Escaped(@SerialName("a\\b") val backslash: Int = 0, @SerialName("a\tb") val tab: Int = 0)

    @Serializable
    data class Total(@Serializable(NullAsZero::class) val value: Int)

    @Serializable
    sealed interface Shape

    @Serializable
    data class Circle(val radius: Int) : Shape {
        init {
            check(radius > 0)
        }
    }

    class Count(val value: Int)

    private class Reader<T>(private val read: (Decoder) -> T) : KSerializer<T> {
        override val descriptor = PrimitiveSerialDescriptor("Reader", PrimitiveKind.INT)
        override fun deserialize(decoder: Decoder): T = read(decoder)
        override fun serialize(encoder: Encoder, value: T) = error("Not used")
    }

    /** Accepts null although its descriptor is not nullable. */
    private object NullAsZero : KSerializer<Int> by Reader({ if (it.decodeNotNullMark()) it.decodeInt() else 0 })

    /** Fails if the decoder gives up. */
    private fun <T> decode(body: ByteArray, serializer: KSerializer<T>, json: Json = defaultJson()): T {
        val input = JsonInput(body)
        val value = OnePassJsonDecoder(json, input).decodeSerializableValue(serializer)
        check(input.isComplete())
        return value
    }

    private inline fun <reified T> decode(body: String, json: Json = defaultJson()): T =
        decode(body.encodeToByteArray(), serializer<T>(), json)

    private inline fun <reified T> assertGivesUp(vararg bodies: String, json: Json = defaultJson()) {
        for (body in bodies) assertFails(body) { decode<T>(body, json) }
    }

    @Test
    fun `strings decode every escape sequence and multibyte characters`() {
        val body = """"\"\\\/\b\f\n\r\t\u00e9\uD55C한😀""""
        assertEquals("\"\\/\b\u000C\n\r\té한한😀", decode<String>(body))
        assertEquals(Item(1, note = "é"), decode("""{"\u0069d":1,"note":"é"}"""))
        assertEquals(Escaped(1, 2), decode("""{"a\\b":1,"a\tb":2}"""))
        assertEquals(Escaped(), decode("""{"a\b":1}"""))
        assertGivesUp<Escaped>("{\"a\\\\b\":1,\"a\tb\":2}")
        assertGivesUp<String>(""""\q"""", """"\u12"""", """"\u12g4"""", "\"a\nb\"", "\"\u0000\"", "\"a", "\"a\\\"", "a")
    }

    @Test
    fun `malformed UTF-8 is not replaced in values, keys, or unknown fields`() {
        val malformed = listOf(
            byteArrayOf(-1), byteArrayOf(-30, -126), byteArrayOf(-64, -128), byteArrayOf(-19, -96, -128), byteArrayOf(-12, -112, -128, -128),
        )
        for (body in listOf("""{"id":1,"note":"?"}""", """{"id":1,"note":null,"?":1}""", """{"id":1,"note":null,"x":"?"}""")) {
            val (start, end) = body.split('?').map { it.encodeToByteArray() }
            for (bytes in malformed) assertFails(body) { decode(start + bytes + end, Item.serializer()) }
        }
    }

    @Test
    fun `integers accept the full range of their type and nothing else`() {
        assertEquals(listOf(Byte.MIN_VALUE, Byte.MAX_VALUE), decode("[-128,127]"))
        assertEquals(listOf(Short.MIN_VALUE, Short.MAX_VALUE), decode("[-32768,32767]"))
        assertEquals(listOf(Int.MIN_VALUE, Int.MAX_VALUE), decode("[-2147483648,2147483647]"))
        assertEquals(listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0), decode("[-9223372036854775808,9223372036854775807,-0]"))
        assertEquals(12, decode(""""12""""))
        assertGivesUp<Byte>("128", "-129")
        assertGivesUp<Short>("32768", "-32769")
        assertGivesUp<Int>("2147483648", "-2147483649", "1.0", "1e2", "01", "-", "+1", "1a", """"1 """", "null")
        assertGivesUp<Long>("9223372036854775808", "-9223372036854775809", "18446744073709551617", "99999999999999999999")
        assertGivesUp<UInt>("-1")
    }

    @Test
    fun `floating-point numbers follow the JSON grammar and are finite`() {
        assertEquals(listOf(-0.0, 1.5e-3, 100.0), decode("[-0.0,1.5e-3,1E+2]"))
        assertGivesUp<Double>("1e999", "NaN", "Infinity", ".5", "1.", "01.5", "1e", "1.5f", "0x1p3")
        assertGivesUp<Float>("1e39")
    }

    @Test
    fun `properties can come in any order and the last duplicate wins`() {
        assertEquals(Item(2, "Ada", null), decode(""" { "note" : null , "id" : 1 , "name" : "Ada" , "id" : 2 } """))
    }

    @Test
    fun `map keys are numbers or enums in quotes`() {
        assertEquals(mapOf(1 to Color.RED, 2 to null), decode<Map<Int, Color?>>("""{"1":"RED","2":null}"""))
        assertEquals(mapOf(Color.BLUE to 1), decode<Map<Color, Int>>("""{"BLUE":1}"""))
        assertGivesUp<Map<Int, Int>>("{1:1}", """{"1" 1}""", """{"1":1,}""", """{"1"}""")
    }

    @Test
    fun `unknown fields are skipped only when their syntax is valid`() {
        fun body(extra: String) = """{"id":1,"extra":$extra,"note":null}"""
        for (valid in listOf("""[null,true,false,-1.2e-3,"\u00e9"]""", """{"a":{"b":[]},"c":{}}""")) {
            assertEquals(Item(1, note = null), decode(body(valid)))
        }
        val invalid = listOf(
            "", "invalid", "truth", "01", "1e+", "[1 2]", "[1,]", "[,1]", "[1}",
            """{"x":}""", "{x:1}", """{"x" 1}""", """"\q"""", "\"\n\"",
        )
        for (extra in invalid) assertGivesUp<Item>(body(extra))
        assertGivesUp<Item>(body("1"), json = Json)

        val shallow = Json(defaultJson()) { maxNestingDepth = 2 }
        assertEquals(Item(1, note = null), decode(body("[]"), shallow))
        assertGivesUp<Item>(body("[[]]"), json = shallow)
        assertGivesUp<List<List<List<Int>>>>("[[[]]]", json = shallow)
    }

    @Test
    fun `the body must contain exactly one complete value`() {
        assertEquals(1, decode(" \t\r\n1 \t\r\n"))
        assertGivesUp<Int>("", " ", "1 2", "1,", "1\u0000", "\uFEFF1")
        assertGivesUp<List<Int>>("[1", "[1,", "[1,]", "[1 2]", "[1}", "[1]]")
        assertGivesUp<Item>("""{"id":1,"note":null""", """{"id":1,"note":null,}""")
        assertGivesUp<Item>("""{"id" 1,"note":null}""", """{"id":1 "note":null}""")
    }

    @Test
    fun `a serializer cannot hide a failure`() {
        val intOrZero = Reader { runCatching { it.decodeInt() }.getOrDefault(0) }
        assertEquals(1, decode("1".encodeToByteArray(), intOrZero))
        assertFails { decode("2147483648".encodeToByteArray(), intOrZero) }
        // The JSON decoder adds the path of the missing field to this message.
        val errorMessage = Reader { decoder -> runCatching { decoder.decodeSerializableValue(Item.serializer()) }.exceptionOrNull()?.message }
        assertFails { decode("{}".encodeToByteArray(), errorMessage) }
    }

    @Test
    fun `a serializer must read exactly one value for each element`() {
        var reads = 0
        val skipsFirst = Reader { if (reads++ == 0) 0 else it.decodeInt() }
        assertFails { decode("[,1]".encodeToByteArray(), ListSerializer(skipsFirst)) }
        assertFails { decode("[1 2]".encodeToByteArray(), ListSerializer(Reader { it.decodeInt() + it.decodeInt() })) }
    }

    @Test
    fun `a collection ends after a failure so that a serializer cannot loop forever`() {
        val descriptor = ListSerializer(Int.serializer()).descriptor
        val list = OnePassJsonDecoder(defaultJson(), JsonInput("[x]".encodeToByteArray())).beginStructure(descriptor)
        assertFails { list.decodeIntElement(descriptor, list.decodeElementIndex(descriptor)) }
        assertEquals(CompositeDecoder.DECODE_DONE, list.decodeElementIndex(descriptor))
    }

    @Test
    fun `an absent nullable property is null only without explicit nulls`() {
        val implicit = Json { explicitNulls = false }
        assertEquals(Item(1, note = null), decode("""{"id":1}""", implicit))
        assertEquals(Total(0), decode("""{"value":null}""", implicit))
        assertGivesUp<Total>("{}", json = implicit)
        assertGivesUp<Item>("""{"id":1}""")
    }

    @Test
    fun `trees, polymorphic types, and alternative names need the JSON decoder`() {
        assertGivesUp<JsonElement>("1")
        assertGivesUp<Shape>("""{"type":"Circle","radius":1}""")
        assertEquals(Renamed(1), decode("""{"new":1}"""))
        assertGivesUp<Renamed>("""{"old":1}""")
    }

    @Test
    fun `a serializer never receives the index of an unknown enum value`() {
        val index = Reader { it.decodeEnum(serializer<Color>().descriptor) }
        assertEquals(1, decode(""""BLUE"""".encodeToByteArray(), index))
        assertFails { decode(""""GREEN"""".encodeToByteArray(), index) }
    }

    @Test
    fun `invalid JSON is a binding error even when a constructor fails before it`() {
        val codec = KotlinxJsonCodec()
        val type = typeOf<List<Circle>>()
        assertFailsWith<IllegalStateException> { codec.read("""[{"radius":0}]""".encodeToByteArray(), type) }
        assertFailsWith<BindingException> { codec.read("""[{"radius":0},invalid]""".encodeToByteArray(), type) }
    }

    @Test
    fun `a type stops using the one-pass decoder after 32 valid bodies in a row that it cannot decode`() {
        var calls = 0
        val serializer = Reader { calls++; Count(it.decodeInt()) }
        val codec = KotlinxJsonCodec(Json { serializersModule = SerializersModule { contextual(Count::class, serializer) } })
        fun callsFor(body: String): Int {
            calls = 0
            codec.read(body.encodeToByteArray(), typeOf<Count>())
            return calls
        }
        // The JSON decoder accepts an exponent in an integer.
        repeat(31) { assertEquals(2, callsFor("1e1")) }
        assertEquals(1, callsFor("1"))
        repeat(40) { assertFailsWith<BindingException> { callsFor("invalid") } }
        repeat(32) { assertEquals(2, callsFor("1e1")) }
        assertEquals(1, callsFor("1e1"))
    }
}
