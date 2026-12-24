package org.vaxcer.web.mvc

import kotlinx.serialization.Serializable
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import org.junit.jupiter.api.Test
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReturnValueWriterTest {
    private val codec = KotlinxJsonCodec()

    private suspend inline fun <reified T> write(
        elements: Flow<T>,
        headers: HttpHeaders = HttpHeaders(),
        vararg accept: String,
    ): HttpResponse {
        val requestHeaders = HttpHeaders().apply { accept.forEach { add(HttpHeaders.ACCEPT, it) } }
        val request = mockk<HttpRequest> { every { this@mockk.headers } returns requestHeaders }
        val writer = ReturnValueWriter(codec, HttpStatus.OK, typeOf<ResponseEntity<Flow<T>>>())
        return writer.write(ResponseEntity(elements, headers = headers), request)
    }

    private suspend fun HttpResponse.text() = stream!!.toList().joinToString("") { it.decodeToString() }

    @Test
    fun `the response content type determines the stream encoding`() = runTest {
        val cases = mapOf(
            "application/x-ndjson; charset=UTF-8" to "1\n2\n",
            "application/json" to "[1,2]",
            "text/event-stream" to "data:1\n\ndata:2\n\n",
        )
        for ((type, body) in cases) {
            val response = write(flowOf(1, 2), HttpHeaders.of("Content-Type" to type), "application/json", "text/event-stream")
            assertEquals(type, response.headers["Content-Type"])
            assertEquals(body, response.text())
            assertEquals(emptyList(), response.headers.getAll("Vary"))
        }
    }

    @Test
    fun `accepted stream types use exact names and quality across header lines`() = runTest {
        val cases = listOf(
            listOf("text/event-stream;q=0, application/json") to "application/json",
            listOf("application/x-ndjson-extra") to "application/json",
            listOf("application/example;profile=\"one,text/event-stream;q=1,two\"", "application/json") to "application/json",
            listOf("text/event-stream;q=0.1", "APPLICATION/X-NDJSON;Q=0.9") to "application/x-ndjson",
            listOf("application/x-ndjson, text/event-stream") to "application/x-ndjson",
            listOf("text/event-stream, application/x-ndjson") to "text/event-stream",
            listOf("*/*, application/x-ndjson;q=0.1") to "application/json",
            listOf("application/jsonl; charset=utf-8, */*;q=0.1") to "application/jsonl",
        )
        for ((accept, expected) in cases) {
            val response = write(flowOf(1, 2), HttpHeaders(), *accept.toTypedArray())
            assertEquals(expected, response.headers["Content-Type"], accept.toString())
            assertEquals("Accept", response.headers["Vary"])
        }
    }

    @Test
    fun `an accepted UTF-8 charset matches raw bytes only in formats that always use UTF-8`() = runTest {
        for ((type, expected) in listOf("text/plain" to "application/octet-stream", "application/json" to "application/json")) {
            val accept = HttpHeaders.of("Accept" to "$type; charset=UTF-8, application/octet-stream;q=0.5")
            val request = mockk<HttpRequest> { every { headers } returns accept }
            val writer = ReturnValueWriter(codec, HttpStatus.OK, typeOf<ByteArray>(), listOf(type, "application/octet-stream"))
            val response = writer.write(byteArrayOf(0xE9.toByte()), request)
            assertEquals(expected, response.headers["Content-Type"])
        }
    }

    @Test
    fun `a negotiated stream preserves existing Vary fields on the default response`() = runTest {
        for ((vary, expected) in listOf("Origin" to listOf("Origin", "Accept"), "*" to listOf("*"), "Origin, accept" to listOf("Origin, accept"))) {
            val headers = HttpHeaders.of("Vary" to vary)
            val response = write(flowOf(1), headers)
            assertEquals("application/json", response.headers["Content-Type"])
            assertEquals(expected, response.headers.getAll("Vary"))
            assertEquals(listOf(vary), headers.getAll("Vary"))
        }
    }

    @Test
    fun `statuses without content skip serialization and content type selection`() = runTest {
        val request = mockk<HttpRequest>()
        for (code in listOf(204, 205, 304)) {
            val status = HttpStatus.valueOf(code)
            val writer = ReturnValueWriter(mockk(), status, typeOf<Int>())
            val response = writer.write(42, request)
            assertEquals(status, response.status)
            assertTrue(response.body.isEmpty())
            assertEquals(null, response.headers[HttpHeaders.CONTENT_TYPE])
        }
    }

    @Test
    fun `a not modified response varies by Accept like the full response it revalidates`() = runTest {
        val request = mockk<HttpRequest> { every { headers } returns HttpHeaders() }
        val writers = listOf(
            ReturnValueWriter(codec, HttpStatus.OK, typeOf<ResponseEntity<Flow<Int>>>()),
            ReturnValueWriter(codec, HttpStatus.OK, typeOf<ResponseEntity<Flow<*>>>()),
            ReturnValueWriter(codec, HttpStatus.OK, typeOf<ResponseEntity<String>>(), produces = listOf("text/plain", "application/json")),
        )
        for (writer in writers) {
            val response = writer.write(ResponseEntity<Any>(null, HttpStatus.NOT_MODIFIED, HttpHeaders.of("Vary" to "Origin")), request)
            assertEquals(listOf("Origin", "Accept"), response.headers.getAll("Vary"))
            assertEquals(null, response.stream)
        }
    }

    @Test
    fun `text is encoded in the charset of its declared content type`() = runTest {
        val latin1 = HttpHeaders.of("Content-Type" to "text/plain;charset=ISO-8859-1")
        val stream = write(flowOf("é"), latin1)
        assertEquals(listOf(0xE9.toByte()), stream.stream!!.toList().flatMap { it.toList() })
        val request = mockk<HttpRequest> { every { headers } returns HttpHeaders() }
        val text = ReturnValueWriter(codec, HttpStatus.OK, typeOf<ResponseEntity<String>>()).write(ResponseEntity("é", headers = latin1.copy()), request)
        assertEquals(listOf(0xE9.toByte()), text.body.toList())
    }

    @Test
    fun `an event stream and a custom byte stream keep their fixed formats`() = runTest {
        val event = write(flowOf(ServerSentEvent("ready")), HttpHeaders(), "application/json")
        assertEquals("text/event-stream", event.headers["Content-Type"])
        assertEquals("data:ready\n\n", event.text())
        assertEquals(emptyList(), event.headers.getAll("Vary"))
        val bytes = write(flowOf("abc".encodeToByteArray()), HttpHeaders.of("Content-Type" to "application/pdf"), "text/event-stream")
        assertEquals("application/pdf", bytes.headers["Content-Type"])
        assertEquals("abc", bytes.text())
    }

    @Test
    fun `SSE adds a separator only when a field value starts with an ASCII space`() = runTest {
        val event = ServerSentEvent(" first\n  second\n \n\tthird\n", event = " update", id = "\n42")
        val response = write(flowOf(event))
        assertEquals("id:  42\nevent:  update\ndata:  first\ndata:   second\ndata:  \ndata:\tthird\ndata:\n\n", response.text())
    }

    @Test
    fun `an offloaded byte stream copies each chunk before the producer reuses its buffer`() = runTest {
        val buffer = ByteArray(1)
        val source = flow {
            for (value in 1..2) {
                buffer[0] = value.toByte()
                emit(buffer)
            }
        }
        val request = mockk<HttpRequest> { every { headers } returns HttpHeaders() }
        val writer = ReturnValueWriter(codec, HttpStatus.OK, typeOf<Flow<ByteArray>>(), offload = true)
        for (value in listOf(source, HttpResponse.stream(source))) {
            val chunks = writer.write(value, request).stream!!.toList()
            assertEquals(listOf<Byte>(1, 2), chunks.map { it.single() })
        }
    }

    @Serializable
    private sealed interface Pet

    @SerialName("cat")
    @Serializable
    private data class Cat(val name: String) : Pet

    private interface Shape

    @Serializable
    @SerialName("circle")
    private data class Circle(val radius: Int) : Shape

    @Serializable
    private open class Animal(val name: String = "Rex")

    @Serializable
    private class Dog(val breed: String) : Animal()

    @Test
    fun `a declared base class limits the response to its own properties`() = runTest {
        val writer = ReturnValueWriter(codec, HttpStatus.OK, typeOf<Animal>())
        assertEquals("""{"name":"Rex"}""", writer.write(Dog("lab"), mockk()).body.decodeToString())
    }

    @Test
    fun `a non-sealed interface requires its implementations in the application module`() = runTest {
        val type = typeOf<List<Shape>>()
        val circles = listOf(Circle(1))
        assertFailsWith<SerializationException> {
            ReturnValueWriter(codec, HttpStatus.OK, type).write(circles, mockk())
        }
        val json = Json {
            serializersModule = SerializersModule { polymorphic(Shape::class) { subclass(Circle::class) } }
        }
        val writer = ReturnValueWriter(KotlinxJsonCodec(json), HttpStatus.OK, type)
        assertEquals("""[{"type":"circle","radius":1}]""", writer.write(circles, mockk()).body.decodeToString())
    }

    @Test
    fun `containers keep the type IDs and the subclass properties of their elements`() = runTest {
        val request = mockk<HttpRequest> { every { headers } returns HttpHeaders() }
        suspend fun json(type: KType, value: Any) = ReturnValueWriter(codec, HttpStatus.OK, type).write(value, request)
        val cat = Cat("Coco")
        val expected = "{\"type\":\"cat\",\"name\":\"Coco\"}"
        assertEquals("[$expected]", json(typeOf<List<Pet>>(), listOf(cat)).body.decodeToString())
        assertEquals("[$expected]", json(typeOf<ResponseEntity<List<Pet>>>(), ResponseEntity(listOf(cat))).body.decodeToString())
        assertEquals("{\"a\":$expected}", json(typeOf<Map<String, Pet>>(), mapOf("a" to cat)).body.decodeToString())
        assertEquals("[[$expected]]", json(typeOf<Flow<List<Pet>>>(), flowOf(listOf(cat))).text())
        val events = flowOf(ServerSentEvent(listOf(cat)))
        assertEquals("data:[$expected]\n\n", json(typeOf<Flow<ServerSentEvent<List<Pet>>>>(), events).text())
    }

    @Test
    fun `a dynamic map key preserves the declared value type`() = runTest {
        val cat = Cat("Coco")
        val writer = ReturnValueWriter(codec, HttpStatus.OK, typeOf<Map<*, Pet>>())
        val body = writer.write(mapOf(1 to cat), mockk()).body
        assertEquals(mapOf("1" to cat), codec.read(body, typeOf<Map<String, Pet>>()))
    }

    @Test
    fun `a dynamic pair element preserves the declared type of the other element`() = runTest {
        val pair = Cat("Coco") to mapOf("id" to 1)
        val type = typeOf<Pair<Pet, *>>()
        for (declared in listOf(type, typeOf<Pair<Pet, Map<*, *>>>())) {
            val writer = ReturnValueWriter(codec, HttpStatus.OK, declared)
            assertEquals(pair, codec.read(writer.write(pair, mockk()).body, type))
        }
    }

    @Test
    fun `events written as JSON keep the event object`() = runTest {
        val request = mockk<HttpRequest> { every { headers } returns HttpHeaders() }
        val event = ServerSentEvent(listOf<Pet>(Cat("Coco")), id = "7")
        val expected = """{"data":[{"type":"cat","name":"Coco"}],"event":null,"id":"7","retry":null,"comment":null}"""
        val single = ReturnValueWriter(codec, HttpStatus.OK, typeOf<ServerSentEvent<List<Pet>>>()).write(event, request)
        assertEquals(expected, single.body.decodeToString())
        for ((type, body) in mapOf("application/json" to "[$expected]", "application/x-ndjson" to "$expected\n")) {
            assertEquals(body, write(flowOf(event), HttpHeaders.of("Content-Type" to type)).text())
        }
    }

    @Test
    fun `an explicit SSE response keeps the handler's cache and buffering headers`() = runTest {
        val headers = HttpHeaders.of("Content-Type" to "text/event-stream", "Cache-Control" to "no-store", "X-Accel-Buffering" to "yes")
        val response = write(flowOf("ready"), headers)
        assertEquals("no-store", response.headers["Cache-Control"])
        assertEquals("yes", response.headers["X-Accel-Buffering"])
    }
}
