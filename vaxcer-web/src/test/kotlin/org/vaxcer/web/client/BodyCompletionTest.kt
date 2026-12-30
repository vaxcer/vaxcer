package org.vaxcer.web.client

import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.Flow.Subscription
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BodyCompletionTest {
    private val codec = KotlinxJsonCodec()

    private enum class Format(val contentType: String, val record: String, val invalidRecord: String) {
        NDJSON("application/x-ndjson", "1\n", "x\n") {
            override fun read(response: ClientResponse): Flow<Any> = response.ndjson(Int::class.java, LIMIT)
        },
        SSE("text/event-stream", "data: 1\n\n", "data: x\n\n") {
            override fun read(response: ClientResponse): Flow<Any> = response.sse(Int::class.java, LIMIT)
        };

        abstract fun read(response: ClientResponse): Flow<Any>
    }

    private fun response(
        format: Format,
        chunks: Flow<ByteArray>,
        lifetime: CompletableJob = Job(),
        status: Int = 200,
        contentType: String = format.contentType,
    ) = ClientResponse(
        HttpMethod.GET, URI("https://example.com"), HttpStatus.valueOf(status),
        HttpHeaders.of("Content-Type" to contentType), null, codec, chunks, lifetime,
    )

    private fun ClientResponse.recordOutcomes(): List<Throwable?> =
        mutableListOf<Throwable?>().also { outcomes -> onBodyCompletion { outcomes.add(it) } }

    private fun chunk(text: String): Flow<ByteArray> = flowOf(text.encodeToByteArray())

    @Test
    fun `when the whole body is read then every observer gets one successful outcome`() = runTest {
        for (format in Format.entries) {
            val response = response(format, chunk(format.record))
            val first = response.recordOutcomes()
            val second = response.recordOutcomes()
            assertTrue(first.isEmpty())

            assertEquals(1, format.read(response).toList().size)

            assertEquals(listOf<Throwable?>(null), first)
            assertEquals(listOf<Throwable?>(null), second)
            assertEquals(listOf<Throwable?>(null), response.recordOutcomes())
        }
    }

    @Test
    fun `when the transport fails then observers get the original failure and the collector gets the wrapped one`() = runTest {
        for (format in Format.entries) {
            val failure = IOException("connection reset")
            val response = response(format, flow {
                emit(format.record.encodeToByteArray())
                throw failure
            })
            val outcomes = response.recordOutcomes()

            val thrown = assertFailsWith<WebClientRequestException> { format.read(response).collect() }

            assertSame(failure, thrown.cause)
            assertSame(failure, outcomes.single())
        }
    }

    @Test
    fun `when the subscriber reports an error after a batch then the record arrives before the failure`() = runTest {
        val lifetime = Job()
        val subscriber = StreamingBodySubscriber(lifetime)
        val response = response(Format.NDJSON, subscriber.body.toCompletableFuture().join(), lifetime)
        val outcomes = response.recordOutcomes()
        subscriber.onSubscribe(object : Subscription {
            override fun request(n: Long) = Unit
            override fun cancel() = Unit
        })
        subscriber.onNext(listOf(ByteBuffer.wrap("1\n".encodeToByteArray())))
        subscriber.onError(IOException("connection reset"))

        val seen = mutableListOf<Any>()
        assertFailsWith<WebClientRequestException> { Format.NDJSON.read(response).toList(seen) }

        assertEquals(listOf<Any>(1), seen)
        assertIs<IOException>(outcomes.single())
    }

    @Test
    fun `when the collector stops early or fails then the outcome is a cancellation`() = runTest {
        for (format in Format.entries) {
            val stopped = response(format, chunk(format.record))
            val stoppedOutcomes = stopped.recordOutcomes()
            format.read(stopped).first()
            assertIs<CancellationException>(stoppedOutcomes.single())

            val failed = response(format, chunk(format.record))
            val failedOutcomes = failed.recordOutcomes()
            assertFailsWith<IOException> { format.read(failed).collect { throw IOException("disk full") } }
            assertIs<CancellationException>(failedOutcomes.single())
        }
    }

    @Test
    fun `when the data is invalid or too large then the outcome is a cancellation`() = runTest {
        for (format in Format.entries) {
            for (text in listOf(format.invalidRecord, "1".repeat(LIMIT.toInt() + 1))) {
                val response = response(format, chunk(text))
                val outcomes = response.recordOutcomes()
                assertFailsWith<WebClientException> { format.read(response).collect() }
                assertIs<CancellationException>(outcomes.single())
            }
        }
    }

    @Test
    fun `when the content type is wrong then observers get one cancellation before the body is read`() = runTest {
        for (format in Format.entries) {
            val lifetime = Job()
            val response = response(format, flow { error("Unexpected read") }, lifetime, contentType = "text/html")
            val outcomes = response.recordOutcomes()

            assertFailsWith<WebClientException> { format.read(response).collect() }
            assertIs<CancellationException>(outcomes.single())

            lifetime.cancel()
            assertEquals(1, outcomes.size)
        }
    }

    @Test
    fun `when the caller is cancelled then the outcome is a cancellation`() = runTest {
        for (format in Format.entries) {
            val waiting = CompletableDeferred<Unit>()
            val response = response(format, flow {
                emit(format.record.encodeToByteArray())
                waiting.complete(Unit)
                awaitCancellation()
            })
            val outcomes = response.recordOutcomes()
            val collection = launch { format.read(response).collect() }
            waiting.await()
            assertTrue(outcomes.isEmpty())

            collection.cancelAndJoin()

            assertIs<CancellationException>(outcomes.single())
        }
    }

    @Test
    fun `when an unread response is discarded then the outcome is a cancellation`() {
        val request = Job()
        val outcomes = response(Format.NDJSON, chunk("1\n"), Job(request)).recordOutcomes()
        assertTrue(outcomes.isEmpty())

        request.cancel()

        assertIs<CancellationException>(outcomes.single())
    }

    @Test
    fun `when an observer throws then other observers and the collector still get the transport failure`() = runTest {
        val failure = IOException("connection reset")
        val response = response(Format.NDJSON, flow { throw failure })
        response.onBodyCompletion { error("observer failure") }
        val outcomes = response.recordOutcomes()

        val thrown = assertFailsWith<WebClientRequestException> { Format.NDJSON.read(response).collect() }

        assertSame(failure, thrown.cause)
        assertSame(failure, outcomes.single())
    }

    @Test
    fun `when a streaming status has no body then the outcome is successful`() = runTest {
        for (format in Format.entries) {
            val response = response(format, flow { error("Unexpected read") }, status = 204)
            val outcomes = response.recordOutcomes()
            assertTrue(format.read(response).toList().isEmpty())
            assertEquals(listOf<Throwable?>(null), outcomes)
        }
    }

    @Test
    fun `when the response is buffered then observers run immediately and cannot throw`() {
        val response = ClientResponse(HttpMethod.GET, URI("https://example.com"), HttpStatus.OK, HttpHeaders.of(), ByteArray(0), codec)
        response.onBodyCompletion { error("observer failure") }
        assertEquals(listOf<Throwable?>(null), response.recordOutcomes())
    }

    private companion object {
        const val LIMIT = 20L
    }
}
