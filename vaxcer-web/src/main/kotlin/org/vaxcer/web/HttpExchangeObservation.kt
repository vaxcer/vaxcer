package org.vaxcer.web

import org.vaxcer.web.filter.DeferredObserver
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpResponse
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

/** Called when the response finishes or the connection closes. The route is the registered pattern, or null before a match. */
public fun interface HttpExchangeObserver {
    public fun finished(method: HttpMethod, route: String?, status: Int?, completed: Boolean, elapsedNanos: Long)
}

/** Optional server measurements. Callbacks run on the I/O threads and must not block. */
public interface HttpServerObserver : HttpExchangeObserver {
    /** Time between samples on each I/O thread. Zero disables sampling. */
    public val eventLoopLagInterval: Duration
    public fun eventLoopLag(loopIndex: Int, elapsedNanos: Long)
    /** +1 at admission, -1 after the final write or disconnect. */
    public fun activeRequests(delta: Int) {}
    public fun requestRejected() {}
    public fun responseWriteTimedOut() {}
}

/** Observation data shared by the transport and router for a single request. */
public class HttpExchangeObservation(public val method: HttpMethod) : AbstractCoroutineContextElement(Key) {
    public val startedAt: Long = System.nanoTime()
    @Volatile public var route: String? = null
        internal set
    public var status: Int? = null
    @Volatile public var disconnected: Boolean = false

    /** True while a request timeout can still replace the response. */
    internal var defersObservers: Boolean = false

    /** The observer of the outermost filter that waits for the final response. */
    internal var deferredObserver: DeferredObserver? = null

    /** Runs the deferred observers and returns the response to send. */
    internal suspend fun finishObservers(response: HttpResponse?, failure: Throwable?): HttpResponse? {
        val observer = deferredObserver
        defersObservers = false
        deferredObserver = null
        return if (observer == null) response else observer.run(response, failure)
    }

    public companion object Key : CoroutineContext.Key<HttpExchangeObservation>
}
