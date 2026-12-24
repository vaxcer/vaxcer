package org.vaxcer.web.client

import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HttpInterfaceClientTest {
    private val codec = KotlinxJsonCodec()

    private interface Counters {
        @PostMapping("/count")
        suspend fun count(@RequestBody count: UInt): UInt
    }

    @Test
    fun `an unsigned body keeps its Kotlin value across the client proxy`() = runTest {
        val interceptor = ClientInterceptor { request, _ ->
            assertEquals("4294967295", request.body?.decodeToString())
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), request.body, codec)
        }
        WebClient.create("https://example.com", interceptors = listOf(interceptor)).use { client ->
            val counters = HttpInterfaceClients.create(Counters::class, client)
            assertEquals(UInt.MAX_VALUE, counters.count(UInt.MAX_VALUE))
        }
    }

    @Serializable
    @JvmInline
    value class Label(val text: String?)

    private interface Labels {
        @PostMapping("/label")
        suspend fun save(@RequestBody label: Label)

        @PostMapping("/optional")
        suspend fun saveOptional(@RequestBody label: Label?)
    }

    @Test
    fun `a wrapped null sends JSON null and an absent label omits the body`() = runTest {
        val bodies = mutableListOf<String?>()
        val interceptor = ClientInterceptor { request, _ ->
            bodies += request.body?.decodeToString()
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), null, codec)
        }
        WebClient.create("https://example.com", interceptors = listOf(interceptor)).use { client ->
            val labels = HttpInterfaceClients.create(Labels::class, client)
            labels.save(Label(null))
            labels.saveOptional(Label(null))
            labels.saveOptional(null)
            assertEquals(listOf("null", "null", null), bodies)
        }
    }

    @RequestMapping("/orders")
    private interface Orders {
        @GetMapping("/{id}")
        fun items(@PathVariable id: String, @RequestParam page: Int): Flow<List<Long>>

        @GetMapping
        fun ids(): Flow<Int>

        @GetMapping
        suspend fun stream(@RequestHeader("Accept") accept: String): Flow<Int>

        @GetMapping("/count")
        suspend fun count(): Int
    }

    @Test
    fun `collection sends a fresh request with the bound arguments and preserves generic record types`() = runTest {
        val urls = mutableListOf<String>()
        val interceptor = ClientInterceptor { request, _ ->
            assertEquals("application/x-ndjson", request.headerValue("Accept"))
            urls += request.url.toString()
            val records = "[1,2]\n\n[3]".encodeToByteArray()
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), records, codec)
        }
        WebClient.create("https://example.com", interceptors = listOf(interceptor)).use { client ->
            val stream = HttpInterfaceClients.create(Orders::class, client).items("a/b", 3)
            assertTrue(urls.isEmpty())
            repeat(2) { assertEquals(listOf(listOf(1L, 2L), listOf(3L)), stream.toList()) }
            assertEquals(List(2) { "https://example.com/orders/a%2Fb?page=3" }, urls)
        }
    }

    @Test
    fun `a no-argument stream stops reading when the collector finishes early`() = runTest {
        var stopped = false
        val interceptor = ClientInterceptor { request, _ ->
            val chunks = flow {
                try {
                    emit("1\n".encodeToByteArray())
                    error("Unexpected demand for another chunk")
                } finally {
                    stopped = true
                }
            }
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), null, codec, chunks)
        }
        WebClient.create("https://example.com", interceptors = listOf(interceptor)).use { client ->
            assertEquals(1, HttpInterfaceClients.create(Orders::class, client).ids().first())
            assertTrue(stopped)
        }
    }

    @Test
    fun `suspend methods select a stream or a buffered value by return type`() = runTest {
        val accepts = mutableListOf<String>()
        val interceptor = ClientInterceptor { request, _ ->
            accepts += checkNotNull(request.headerValue("Accept"))
            ClientResponse(request.method, request.url, HttpStatus.OK, HttpHeaders.of(), "7".encodeToByteArray(), codec)
        }
        WebClient.create("https://example.com", interceptors = listOf(interceptor)).use { client ->
            val orders = HttpInterfaceClients.create(Orders::class, client)
            val stream = orders.stream("application/jsonl")
            assertTrue(accepts.isEmpty())
            assertEquals(listOf(7), stream.toList())
            assertEquals(7, orders.count())
            assertEquals(listOf("application/jsonl", "application/json, */*;q=0.5"), accepts)
        }
    }

    private interface GenericStream {
        @GetMapping
        fun <T> rows(): Flow<Map<String, List<T>>>
    }

    private interface ProjectedStream {
        @GetMapping
        fun rows(): Flow<List<*>>
    }

    @Test
    fun `when a nested record type is unresolved then client creation identifies the method`() {
        WebClient.create().use { client ->
            for (type in listOf(GenericStream::class, ProjectedStream::class)) {
                val error = assertFailsWith<IllegalArgumentException> { HttpInterfaceClients.create(type, client) }
                assertTrue("${type.simpleName}.rows" in error.message.orEmpty())
            }
        }
    }

    private interface InvalidStream {
        @GetMapping
        fun ids(): Flow<Int?>
    }

    @Test
    fun `an NDJSON record type must be non-null`() {
        WebClient.create().use { client ->
            val error = assertFailsWith<IllegalArgumentException> { HttpInterfaceClients.create(InvalidStream::class, client) }
            assertTrue("InvalidStream.ids" in error.message.orEmpty())
        }
    }
}
