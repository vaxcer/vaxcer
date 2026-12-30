package org.vaxcer.web.filter

import org.vaxcer.web.HttpExchangeObservation
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

private val log = LoggerFactory.getLogger("org.vaxcer.web.filter.ResponseObservation")

/**
 * Calls [FilterChain.proceed] and passes the result to [observe] once. Use it in a filter that records responses, such as a logging filter.
 *
 * Without a request timeout, [observe] runs as soon as the chain returns or throws. Filters between two observers can change the response.
 *
 * With a request timeout, observers run after the time limit no longer applies, from the innermost filter outwards.
 * The first receives the response that leaves all filters, or the error response that follows the timeout. Each later one receives the previous result.
 * Logs and traces use the caller's context elements, such as tracing and MDC. The caller's job and dispatcher are excluded.
 *
 * - `response` is null if there is no response, for example after a cancellation.
 * - `failure` is the exception that this observer's chain threw, if any. If the chain returned, deferred observers can still receive
 *   a later request timeout or, without one, the exception that prevented the final response, such as an error handler failure.
 *   A failure can accompany an error response.
 *
 * [observe] returns the response to pass on, for example a copy with a wrapped stream. Null keeps `response`.
 * If `response` is null, the return value is ignored. An exception from [observe] is logged and does not change the result.
 */
public suspend fun FilterChain.proceedObserved(
    request: HttpRequest,
    observe: (response: HttpResponse?, failure: Throwable?) -> HttpResponse?,
): HttpResponse {
    val response = try {
        proceed(request)
    } catch (e: Throwable) {
        observeOrDefer(null, e, observe)
        throw e
    }
    return observeOrDefer(response, null, observe) ?: response
}

private suspend fun observeOrDefer(
    response: HttpResponse?,
    failure: Throwable?,
    observe: (HttpResponse?, Throwable?) -> HttpResponse?,
): HttpResponse? {
    val exchange = currentCoroutineContext()[HttpExchangeObservation]
    if (exchange == null || !exchange.defersObservers) return observeSafely(response, failure, observe)
    // The observer must also run after a cancellation. Without a dispatcher change, it never suspends.
    val context = currentCoroutineContext().minusKey(ContinuationInterceptor) + NonCancellable
    exchange.deferredObserver = DeferredObserver(exchange.deferredObserver, context, failure, observe)
    return response
}

private fun observeSafely(
    response: HttpResponse?,
    failure: Throwable?,
    observe: (HttpResponse?, Throwable?) -> HttpResponse?,
): HttpResponse? =
    try {
        val observed = observe(response, failure)
        // Without a response, the next observer must not see a status that the server never sends.
        if (response == null) null else observed ?: response
    } catch (e: Exception) {
        log.warn("Response observer failed", e)
        response
    }

/** An observer that waits for the final response, linked to the observer of the next [inner] filter. */
internal class DeferredObserver(
    private val inner: DeferredObserver?,
    private val context: CoroutineContext,
    private val chainFailure: Throwable?,
    private val observe: (HttpResponse?, Throwable?) -> HttpResponse?,
) {
    /** Runs the observers from the innermost filter outwards and returns the response to send. */
    suspend fun run(response: HttpResponse?, failure: Throwable?): HttpResponse? {
        val observed = if (inner == null) response else inner.run(response, failure)
        return withContext(context) { observeSafely(observed, chainFailure ?: failure, observe) }
    }
}
