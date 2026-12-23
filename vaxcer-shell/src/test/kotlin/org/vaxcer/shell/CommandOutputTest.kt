package org.vaxcer.shell

import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CommandOutputTest {
    private val codec = KotlinxJsonCodec()
    private val bytes = ByteArrayOutputStream()
    private val output = CommandOutput(codec, PrintStream(bytes))
    private fun printed() = bytes.toString(Charsets.UTF_8).replace("\r\n", "\n")

    @Test
    fun `each stream element reaches the output before requesting the next one`() = runTest {
        val values = flow {
            emit(1)
            assertEquals("1\n", printed())
            emit(2)
        }
        output.write(values, null)
        assertEquals("1\n2\n", printed())
    }

    @Test
    fun `JSON streams form one array even when the stream is empty`() = runTest {
        output.write(flowOf(1, 2), OutputFormat.JSON)
        output.write(flowOf<Int>(), OutputFormat.JSON)
        assertEquals("[1,2]\n[]\n", printed())
    }

    @Test
    fun `stream rows retain generic element types for JSON output`() = runTest {
        output.write(flowOf("item" to 1), OutputFormat.NDJSON, typeOf<Flow<Pair<String, Int>>>())
        assertEquals("""{"first":"item","second":1}""" + "\n", printed())
    }

    @Test
    fun `a keyed iterable uses runtime item types for both JSON arrays and individual rows`() = runTest {
        class Batch<K>(val key: K, items: List<Int>) : Iterable<Int> by items

        val batch = Batch("items", listOf(1, 2))
        output.write(batch, OutputFormat.NDJSON, typeOf<Batch<String>>())
        output.write(batch, OutputFormat.JSON, typeOf<Batch<String>>())
        assertEquals("1\n2\n[1,2]\n", printed())
    }

    @Test
    fun `table fields stay aligned when map keys arrive in a different order`() = runTest {
        output.write(listOf(mapOf("id" to 1, "name" to "a\tb"), mapOf("name" to "c", "id" to 2)), null)
        assertEquals("id\tname\n1\ta\\tb\n2\tc\n", printed())
    }

    @Test
    fun `closed output stops collection immediately`() = runTest {
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw IOException("Pipe closed")
        }
        val values = flow {
            emit(1)
            error("Unexpected demand for another row")
        }
        assertFailsWith<IOException> { CommandOutput(codec, PrintStream(broken)).write(values, null) }
    }
}
