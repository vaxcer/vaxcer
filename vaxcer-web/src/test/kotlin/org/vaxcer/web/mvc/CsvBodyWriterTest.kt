package org.vaxcer.web.mvc

import kotlinx.serialization.Contextual
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.modules.SerializersModule
import org.junit.jupiter.api.Test
import java.nio.charset.Charset
import java.nio.charset.UnsupportedCharsetException
import kotlin.reflect.typeOf
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CsvBodyWriterTest {
    @Serializable
    private data class Row(val name: String)

    @Serializable
    private data class Box<T>(val value: T)

    @Serializable
    private data class Node(val child: Node?)

    @Serializable
    @JvmInline
    value class Label(val text: String)

    @Serializable
    private data class Counts(val labels: List<Label>, val counts: List<UInt>)

    private val writer = CsvBodyWriter()

    @Serializable
    private data class Account(@Contextual val accountId: Any, val tags: List<@Contextual Any>, val count: Int = 5)

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `CSV keeps default values and uses the configured JSON names and serializers`() {
        val json = Json {
            encodeDefaults = false
            namingStrategy = JsonNamingStrategy.SnakeCase
            serializersModule = SerializersModule { contextual(Any::class) { String.serializer() } }
        }
        val type = typeOf<List<Account>>()
        val csv = BuiltinBodyFormats(json).writers.filterIsInstance<CsvBodyWriter>().single()
        assertFalse(writer.supports(type))
        assertTrue(csv.supports(type))
        val rows = listOf(Account("A1", listOf("a", "b")))
        assertEquals("account_id,tags,count\nA1,a;b,5\n", csv.write(rows, type, "text/csv").decodeToString())
    }

    @Test
    fun `an empty value in a single column still produces a record`() {
        val bytes = writer.write(listOf(Row(""), Row("Ada")), typeOf<List<Row>>(), "text/csv")
        assertEquals("name\n\"\"\nAda\n", bytes.decodeToString())
    }

    @Serializable
    private data class Count(@SerialName("item.count") @EncodeDefault(EncodeDefault.Mode.NEVER) val count: Int = 5)

    @Test
    fun `CSV distinguishes omitted fields from null objects and preserves dots in field names`() {
        val csv = writer.withJson(Json { explicitNulls = false })
        val type = typeOf<List<Box<Count?>>>()
        val rows = listOf(Box(null), Box(Count(7)))
        assertEquals("value.item.count\n\"\"\n7\n", csv.write(rows, type, "text/csv").decodeToString())
        val error = assertFailsWith<IllegalStateException> { csv.write(listOf(Box(Count())), type, "text/csv") }
        assertTrue(error.message.orEmpty().contains("value.item.count"))
    }

    @Test
    fun `value classes in a list share a CSV cell when they wrap plain values`() {
        val row = Counts(listOf(Label("a"), Label("b")), listOf(0u, UInt.MAX_VALUE))
        val bytes = writer.write(row, typeOf<Counts>(), "text/csv")
        assertEquals("labels,counts\na;b,0;4294967295\n", bytes.decodeToString())
    }

    @Test
    fun `nested generic rows produce a column for each leaf`() {
        val bytes = writer.write(Box(Box("Ada")), typeOf<Box<Box<String>>>(), "text/csv")
        assertEquals("value.value\nAda\n", bytes.decodeToString())
    }

    @Test
    fun `a recursive row cannot have a fixed set of columns`() {
        assertFalse(writer.supports(typeOf<Node>()))
    }

    @Test
    fun `the declared charset applies to CSV rows`() {
        val bytes = writer.write(listOf(Row("Привет")), typeOf<List<Row>>(), "text/csv; charset=windows-1251")
        assertContentEquals("name\nПривет\n".toByteArray(Charset.forName("windows-1251")), bytes)
    }

    @Test
    fun `a quoted charset applies to a single CSV object`() {
        val bytes = writer.write(Row("한글"), typeOf<Row>(), "text/csv; header=present; Charset=\"EUC-KR\"")
        assertContentEquals("name\n한글\n".toByteArray(Charset.forName("EUC-KR")), bytes)
    }

    @Test
    fun `CSV defaults to UTF-8 without a charset`() {
        val bytes = writer.write(Row("한글"), typeOf<Row>(), "text/csv")
        assertContentEquals("name\n한글\n".encodeToByteArray(), bytes)
    }

    @Test
    fun `an empty list uses the declared charset for the header`() {
        val bytes = writer.write(emptyList<Row>(), typeOf<List<Row>>(), "text/csv; charset=UTF-16LE")
        assertContentEquals("name\n".toByteArray(Charsets.UTF_16LE), bytes)
    }

    @Test
    fun `the writer rejects an unsupported charset`() {
        assertFailsWith<UnsupportedCharsetException> {
            writer.write(Row("test"), typeOf<Row>(), "text/csv; charset=unknown-charset")
        }
    }
}
