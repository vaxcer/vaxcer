package org.vaxcer.web.client

import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.net.URI
import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

/**
 * Settings for [RetryInterceptor].
 *
 * [maxAttempts] counts the first attempt. The delay before attempt `n + 1` is [initialBackoff] multiplied by
 * [multiplier] `n - 1` times, limited to [maxBackoff], with a random reduction of up to half.
 */
public data class RetryPolicy(
    val maxAttempts: Int = 3,
    val initialBackoff: Duration = 100.milliseconds,
    val maxBackoff: Duration = 2.seconds,
    val multiplier: Double = 2.0,
    /** Response statuses that start another attempt. */
    val statuses: Set<Int> = setOf(502, 503, 504),
    /** Only these methods are retried. The defaults are idempotent, so the server can process them twice safely. */
    val methods: Set<HttpMethod> = setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.PUT, HttpMethod.DELETE),
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1: $maxAttempts" }
        require(!initialBackoff.isNegative() && !maxBackoff.isNegative()) { "Backoff durations must not be negative" }
        require(multiplier >= 1.0) { "multiplier must be at least 1.0: $multiplier" }
    }
}

/**
 * Sends a request again after a connection error, a timeout, or a response with a status in [RetryPolicy.statuses].
 * It does not retry other methods than [RetryPolicy.methods], an open [CircuitBreakerInterceptor], or a response that exceeds the size limit.
 *
 * A `Retry-After` value, in seconds or as an HTTP date, replaces the computed delay. If that delay exceeds
 * [RetryPolicy.maxBackoff], the interceptor returns the response without another attempt.
 */
public class RetryInterceptor internal constructor(
    private val policy: RetryPolicy,
    private val random: Random,
    private val clock: Clock = Clock.systemUTC(),
) : ClientInterceptor {
    public constructor(policy: RetryPolicy = RetryPolicy()) : this(policy, Random.Default)

    override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
        if (request.method !in policy.methods) return next.proceed(request)
        var attempt = 1
        while (true) {
            val wait = try {
                val response = next.proceed(request)
                if (attempt == policy.maxAttempts || response.status.code !in policy.statuses) return response
                val retryAfter = retryAfter(response.headers[HttpHeader.RETRY_AFTER])
                if (retryAfter != null && retryAfter > policy.maxBackoff) return response
                retryAfter ?: backoff(attempt)
            } catch (e: WebClientRequestException) {
                if (attempt == policy.maxAttempts || e.isResponseTooLarge()) throw e
                backoff(attempt)
            }
            delay(wait)
            attempt++
        }
    }

    /** Reads delay seconds or an IMF-fixdate such as `Sun, 06 Nov 1994 08:49:37 GMT`. Returns null for other values. */
    private fun retryAfter(value: String?): Duration? {
        val text = value?.trim() ?: return null
        text.toLongOrNull()?.let { return if (it >= 0) it.seconds else null }
        val date = try {
            ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        } catch (_: DateTimeParseException) {
            return null
        }
        return java.time.Duration.between(clock.instant(), date).toKotlinDuration().coerceAtLeast(Duration.ZERO)
    }

    private fun backoff(attempt: Int): Duration {
        var base = policy.initialBackoff
        repeat(attempt - 1) { base = (base * policy.multiplier).coerceAtMost(policy.maxBackoff) }
        base = base.coerceAtMost(policy.maxBackoff)
        // Spread retries from many clients so that they do not reach a recovering server at the same moment.
        return base * (0.5 + random.nextDouble() / 2)
    }
}

/** Settings for [CircuitBreakerInterceptor]. */
public data class CircuitBreakerPolicy(
    /** Consecutive failures to one host that open the circuit. */
    val failureThreshold: Int = 5,
    /** Time that an open circuit rejects requests before it lets one trial request through. */
    val openDuration: Duration = 30.seconds,
    /** Response statuses that count as failures. Connection errors and timeouts always count, including those while a streaming body is read. */
    val failureStatuses: Set<Int> = setOf(500, 502, 503, 504),
) {
    init {
        require(failureThreshold >= 1) { "failureThreshold must be at least 1: $failureThreshold" }
        require(openDuration.isPositive()) { "openDuration must be positive: $openDuration" }
    }
}

/** An open circuit rejected the request without sending it. */
public class CircuitBreakerOpenException(
    public val method: HttpMethod,
    public val uri: URI,
) : WebClientException("$method $uri was not sent because the circuit for ${uri.scheme}://${uri.authority} is open")

/**
 * Stops sending requests to a host after [CircuitBreakerPolicy.failureThreshold] consecutive failures.
 * Each scheme, host, and port has its own circuit. Names that differ only in case or in an explicit default port share it.
 *
 * While the circuit is open, requests fail at once with [CircuitBreakerOpenException]. After
 * [CircuitBreakerPolicy.openDuration], one trial request goes through. Its success closes the circuit, and its failure opens it again.
 *
 * A streaming response counts when its body ends, unless its status already counts as a failure. A body read to the end is a success,
 * and a transport failure is a failure. If the caller stops or fails, the data is invalid, or the size limit is exceeded before the end
 * of the body is read, neither the failure count nor the circuit state changes. After the end is read, these events do not undo the success.
 * A streaming trial blocks other requests until its body ends. If its status counts as a failure, the circuit opens again at once.
 */
public class CircuitBreakerInterceptor internal constructor(
    private val policy: CircuitBreakerPolicy,
    private val nanoTime: () -> Long,
) : ClientInterceptor {
    public constructor(policy: CircuitBreakerPolicy = CircuitBreakerPolicy()) : this(policy, System::nanoTime)

    private val circuits = ConcurrentHashMap<String, Circuit>()

    override suspend fun intercept(request: ClientRequest, next: ClientExchange): ClientResponse {
        val uri = request.url
        val circuit = circuits.computeIfAbsent(origin(uri)) { Circuit() }
        val permit = circuit.tryAcquire() ?: throw CircuitBreakerOpenException(request.method, uri)
        val response = try {
            next.proceed(request)
        } catch (e: WebClientRequestException) {
            // The host answered an oversized response, so neither count it as a failure nor let it close the circuit.
            circuit.release(permit, failed = if (e.isResponseTooLarge()) null else true)
            throw e
        } catch (e: Throwable) {
            // Cancellation and interceptor errors say nothing about the host. Free the trial slot without counting them.
            circuit.release(permit, failed = null)
            throw e
        }
        val failedStatus = response.status.code in policy.failureStatuses
        if (failedStatus || !response.isStreaming) {
            circuit.release(permit, failed = failedStatus)
        } else {
            response.onBodyCompletion { cause ->
                circuit.release(permit, failed = if (cause is CancellationException) null else cause != null)
            }
        }
        return response
    }

    /** [trial] marks the half-open request. [generation] counts how often the circuit had opened when the request started. */
    private class Permit(val trial: Boolean, val generation: Long)

    private inner class Circuit {
        private var failures = 0
        private var openedAt: Long? = null
        private var trialInFlight = false
        private var generation = 0L

        /** Returns null if the circuit rejects the request. */
        @Synchronized
        fun tryAcquire(): Permit? {
            val opened = openedAt ?: return Permit(trial = false, generation)
            if (trialInFlight || nanoTime() - opened < policy.openDuration.inWholeNanoseconds) return null
            trialInFlight = true
            return Permit(trial = true, generation)
        }

        /**
         * A null [failed] leaves the circuit unchanged. Only the trial frees the trial slot. A request that started
         * before the circuit last opened reports an old state of the host, so its result is ignored.
         */
        @Synchronized
        fun release(permit: Permit, failed: Boolean?) {
            val trial = permit.trial
            if (trial) trialInFlight = false else if (permit.generation != generation) return
            when (failed) {
                null -> Unit
                false -> {
                    failures = 0
                    openedAt = null
                }
                true -> {
                    failures++
                    if (trial || failures >= policy.failureThreshold) {
                        if (openedAt == null) generation++
                        openedAt = nanoTime()
                    }
                }
            }
        }
    }
}

/** Lowercases the scheme and host and fills in the default port, as RFC 9110 §4.3.1 compares origins. */
private fun origin(uri: URI): String {
    val scheme = uri.scheme.lowercase()
    val host = uri.host?.lowercase() ?: return "$scheme://${uri.rawAuthority}"
    val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
    return "$scheme://$host:$port"
}

private fun Throwable.isResponseTooLarge(): Boolean = generateSequence(this) { it.cause }.any { it is ResponseTooLargeException }
