package org.vaxcer.web

import org.vaxcer.runtime.BlockingWorkerRejectedException
import org.vaxcer.runtime.currentRequestContextOrNull
import org.vaxcer.web.error.ErrorHandler
import org.vaxcer.web.error.MethodNotAllowedException
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.filter.FilterChain
import org.vaxcer.web.filter.WebFilter
import org.vaxcer.web.http.Form
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.MultipartConfig
import org.vaxcer.web.http.varyBy
import org.vaxcer.web.routing.ApiVersionConfig
import org.vaxcer.web.routing.RouteAccess
import org.vaxcer.web.routing.RouteMatch
import org.vaxcer.web.routing.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * Converts a request into a response. The transport converts between bytes and [HttpRequest]/[HttpResponse].
 * This handler runs filters, matches routes, invokes handlers, and handles errors. Tests can call it without a network connection.
 *
 * Filters run before routing and handler invocation. Handler exceptions become responses before control returns to the filters.
 *
 * - [requestTimeout] limits the time to produce a response, including filters. A timeout cancels the handler.
 *   [ErrorHandler] determines the timeout response, which is 503 by default.
 *   The timeout does not limit a response stream after the handler returns it.
 * - [notFound] handles GET and HEAD requests that match no route, for example to serve static files.
 *   It returns null to keep the 404 response.
 * - [multipart] limits form bodies. Temporary upload files are deleted when this handler returns,
 *   so a response stream must not read them later.
 * - [apiVersion] reads the API version that selects among versioned routes. Without it, requests ask for no version.
 */
@OptIn(ExperimentalVersionOverloading::class)
public class WebHandler(
    public val router: Router,
    private val errorHandler: ErrorHandler,
    filters: List<WebFilter>,
    private val access: RouteAccess?,
    private val requestTimeout: Duration? = null,
    private val notFound: NotFoundHandler? = null,
    private val multipart: MultipartConfig? = null,
    @IntroducedAt("1.5.0") private val apiVersion: ApiVersionConfig? = null,
) {
    public constructor(router: Router, errorHandler: ErrorHandler, filters: List<WebFilter> = emptyList()) :
        this(router, errorHandler, filters, null)

    init {
        require(requestTimeout == null || requestTimeout.isPositive()) { "requestTimeout must be positive: $requestTimeout" }
    }

    private val filters: Array<WebFilter> = filters.toTypedArray()

    /**
     * Returns whether the transport should stream the body. The transport calls this when it receives the request headers.
     * Filters do not participate in this decision.
     */
    public fun acceptsStreamingBody(method: HttpMethod, path: String): Boolean = try {
        (router.matchAnyVersion(method, path) as? RouteMatch.Found)?.route?.handler?.streamingBody == true
    } catch (_: RuntimeException) {
        false // Use the buffered request path to return 400 for a malformed path.
    }

    public suspend fun handle(request: HttpRequest): HttpResponse {
        if (multipart != null) currentRequestContextOrNull()?.set(Form.CONFIG_ATTRIBUTE, multipart)
        try {
            if (requestTimeout == null) return guarded(request) { filterAt(0, request) }
            val supplied = currentCoroutineContext()[HttpExchangeObservation]
            if (supplied != null || filters.isEmpty()) return handleWithin(requestTimeout, request, supplied)
            // The transport supplies the exchange. Filters also need one when a test calls this handler directly.
            val exchange = HttpExchangeObservation(request.method)
            return withContext(exchange) { handleWithin(requestTimeout, request, exchange) }
        } finally {
            Form.deleteTemporaryFiles()
        }
    }

    /** A timeout replaces the result of the filters, so response observers wait until the time limit no longer applies. */
    private suspend fun handleWithin(limit: Duration, request: HttpRequest, exchange: HttpExchangeObservation?): HttpResponse {
        exchange?.defersObservers = true
        var timeout: Throwable? = null
        val response = try {
            withTimeoutOrNull(limit) { guarded(request) { filterAt(0, request) } } ?: run {
                val error = ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Request timed out after $limit")
                timeout = error
                // Do not report or send a response if the request was canceled during error handling.
                handleError(request, error).also { currentCoroutineContext().ensureActive() }
            }
        } catch (e: Throwable) {
            exchange?.finishObservers(null, timeout ?: e)
            throw e
        }
        return exchange?.finishObservers(response, timeout) ?: response
    }

    private suspend fun filterAt(index: Int, request: HttpRequest): HttpResponse {
        if (index == filters.size) return guarded(request) { dispatch(request) }
        val next = FilterChain { filterAt(index + 1, it) }
        return filters[index].filter(request, next)
    }

    private suspend fun dispatch(request: HttpRequest): HttpResponse =
        when (val match = router.match(request.method, request.path, apiVersion?.resolve(request))) {
            is RouteMatch.Found -> {
                currentCoroutineContext()[HttpExchangeObservation]?.route = match.route.pattern.raw
                val routed = RoutedRequest(request, match.pathVariables)
                val response = access?.authorize(routed, match.route) ?: match.route.handler.handle(routed)
                // A shared cache must not serve one version's response for a request that asks for another.
                val header = apiVersion?.header
                if (header != null && match.route.selectedByVersion) response.headers.varyBy(header)
                response
            }
            is RouteMatch.NotFound -> {
                val fallback = if (notFound != null && (request.method == HttpMethod.GET || request.method == HttpMethod.HEAD)) notFound.handle(request) else null
                fallback ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
            }
            is RouteMatch.MethodNotAllowed -> throw MethodNotAllowedException(match.allowed)
            is RouteMatch.UnsupportedVersion -> {
                val supported = match.supported.sorted().joinToString()
                val reason = if (match.version == null) "An API version is required. Supported versions: $supported"
                    else "API version '${match.version}' is not supported. Supported versions: $supported"
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, reason)
            }
        }

    private suspend inline fun guarded(request: HttpRequest, block: () -> HttpResponse): HttpResponse =
        try {
            block()
        } catch (e: Throwable) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            val error = if (e is BlockingWorkerRejectedException) ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, cause = e) else e
            handleError(request, error)
        }

    private suspend fun handleError(request: HttpRequest, error: Throwable): HttpResponse =
        try {
            errorHandler.handle(request, error)
        } catch (_: BlockingWorkerRejectedException) {
            // Advice and custom error handlers can also require a worker. Do not call them again.
            currentCoroutineContext().ensureActive()
            HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
        }

    /** Handles a GET or HEAD request that matches no route. */
    public fun interface NotFoundHandler {
        /** Returns a response, or null to respond with 404. */
        public suspend fun handle(request: HttpRequest): HttpResponse?
    }

    private class RoutedRequest(
        private val delegate: HttpRequest,
        override val pathVariables: Map<String, String>,
    ) : HttpRequest by delegate {
        // Delegation also forwards default implementations, so override members that read pathVariables.
        override fun pathVariable(name: String): String =
            pathVariables[name] ?: throw IllegalArgumentException("Missing path variable: $name")

        override fun toString(): String = delegate.toString()
    }
}
