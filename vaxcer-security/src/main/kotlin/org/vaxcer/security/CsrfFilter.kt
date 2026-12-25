package org.vaxcer.security

import org.vaxcer.core.Ordered
import org.vaxcer.runtime.currentRequestContext
import org.vaxcer.runtime.currentRequestContextOrNull
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.filter.FilterChain
import org.vaxcer.web.filter.WebFilter
import org.vaxcer.web.http.Cookie
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.SameSite
import org.vaxcer.web.http.form
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/** Where [CsrfFilter] keeps the expected token. */
public enum class CsrfTokenStore {
    /** Keeps the token in the HTTP session (synchronizer token pattern). Requires `vaxcer.session.enabled = true`. */
    SESSION,

    /** Sends the token in a cookie that page scripts can read, and compares the submitted token with it (double-submit cookie pattern). */
    COOKIE,
}

/**
 * Settings under `vaxcer.csrf`.
 *
 * ```toml
 * [vaxcer.csrf]
 * enabled = true
 * token-store = "SESSION"
 * ignored-paths = ["/webhooks/github"]
 * ```
 */
public data class CsrfProperties(
    val tokenStore: CsrfTokenStore = CsrfTokenStore.SESSION,
    /** The request header that carries the token. */
    val headerName: String = "X-CSRF-Token",
    /** The form field that carries the token when the request has no token header. */
    val formField: String = "_csrf",
    /** The cookie name for [CsrfTokenStore.COOKIE]. */
    val cookieName: String = "XSRF-TOKEN",
    /** Sends the token cookie only over HTTPS. Applies to [CsrfTokenStore.COOKIE]. */
    val secure: Boolean = true,
    val sameSite: SameSite = SameSite.LAX,
    /** Rejects a request that `Sec-Fetch-Site` or `Origin` shows to come from another origin. */
    val checkOrigin: Boolean = true,
    /** Origins such as `https://admin.example.com` that pass the origin check. */
    val trustedOrigins: Set<String> = emptySet(),
    /** Paths that the filter does not check. `*` matches one segment, and a trailing `**` matches the rest of the path. */
    val ignoredPaths: List<String> = emptyList(),
) {
    init {
        require(headerName.isNotBlank() && formField.isNotBlank()) { "vaxcer.csrf.header-name and vaxcer.csrf.form-field must be nonblank" }
        require(trustedOrigins.all(ORIGIN::matches)) { "vaxcer.csrf.trusted-origins must contain origins such as https://example.com: $trustedOrigins" }
        require(ignoredPaths.all { it.startsWith("/") && "**" !in segments(it).dropLast(1) }) {
            "vaxcer.csrf.ignored-paths must start with '/' and can use '**' only as the last segment: $ignoredPaths"
        }
        cookie("") // Validates the cookie name and attributes at startup.
    }

    // Page scripts read the token from this cookie and send it in the header, so it cannot be HttpOnly.
    internal fun cookie(token: String): Cookie = Cookie(cookieName, token, secure = secure, httpOnly = false, sameSite = sameSite)

    private companion object {
        val ORIGIN = Regex("[a-z][a-z0-9+.-]*://[^/?#]+")
    }
}

/**
 * Rejects state-changing requests that do not carry the CSRF token of the client. Safe methods such as `GET` pass.
 * Use it when browsers authenticate with cookies, for example with [currentSession].
 * Call [currentCsrfToken] to put the token into a page, then send it in the [CsrfProperties.headerName] header
 * or the [CsrfProperties.formField] form field.
 *
 * A failed check returns `403 Forbidden`.
 *
 * `runVaxcer` registers this filter when `vaxcer.csrf.enabled` is true. With the `vaxcer { }` builder, add it yourself:
 * `filter(CsrfFilter(CsrfProperties()))`. The [CsrfTokenStore.SESSION] store also needs a [SessionFilter].
 */
public class CsrfFilter(private val properties: CsrfProperties) : WebFilter, Ordered {
    // Runs inside SessionFilter, so that the session store can hold the token.
    override val order: Int = Ordered.HIGHEST + 300

    private val ignoredPaths = properties.ignoredPaths.map(::segments)

    override suspend fun filter(request: HttpRequest, chain: FilterChain): HttpResponse {
        val cookieToken = if (properties.tokenStore == CsrfTokenStore.COOKIE) request.cookies[properties.cookieName]?.takeIf(::isToken) else null
        val scope = CsrfScope(properties, cookieToken)
        currentRequestContext()[CSRF_SCOPE_KEY] = scope
        if (request.method !in SAFE_METHODS && !ignored(request.path)) {
            if (properties.checkOrigin && crossOrigin(request)) throw ResponseStatusException(HttpStatus.FORBIDDEN, "Cross-origin request rejected")
            val expected = scope.expected()
            val submitted = submittedToken(request)
            if (expected == null || submitted == null || !MessageDigest.isEqual(expected.toByteArray(), submitted.toByteArray())) {
                throw ResponseStatusException(HttpStatus.FORBIDDEN, "Missing or invalid CSRF token")
            }
            scope.verified = true
        }
        val response = chain.proceed(request)
        // A page that holds the token is for one client, so shared caches must not store it.
        return if (scope.used) response.privateCopy(scope.issued?.let(properties::cookie)) else response
    }

    private fun ignored(path: String): Boolean {
        val segments = segments(path)
        return ignoredPaths.any { pattern ->
            val rest = pattern.lastOrNull() == "**"
            val fixed = if (rest) pattern.dropLast(1) else pattern
            (if (rest) segments.size >= fixed.size else segments.size == fixed.size) &&
                fixed.withIndex().all { (i, segment) -> segment == "*" || segment == segments[i] }
        }
    }

    /** Follows the browser headers: `Sec-Fetch-Site` first, then `Origin` against the request origin. A request with neither does not come from a browser. */
    private fun crossOrigin(request: HttpRequest): Boolean {
        val origin = request.headers["Origin"]
        if (origin != null && origin in properties.trustedOrigins) return false
        request.headers["Sec-Fetch-Site"]?.let { return it != "same-origin" && it != "none" }
        if (origin == null) return false
        val host = request.host ?: return true
        // Scheme, host, and effective port must all match (RFC 6454 5). ForwardedHeadersFilter sets them behind a trusted proxy.
        return normalizeOrigin(origin) != normalizeOrigin("${request.scheme}://$host")
    }

    // Browsers omit the default port in Origin, but a forwarded Host can include it.
    private fun normalizeOrigin(origin: String): String {
        val lower = origin.lowercase()
        val defaultPort = when (lower.substringBefore("://")) { "https" -> ":443"; "http" -> ":80"; else -> return lower }
        return lower.removeSuffix(defaultPort)
    }

    private suspend fun submittedToken(request: HttpRequest): String? {
        request.headers[properties.headerName]?.let { return it }
        val type = request.headers[HttpHeaders.CONTENT_TYPE]?.substringBefore(';')?.trim()?.lowercase()
        if (type != "application/x-www-form-urlencoded" && type != "multipart/form-data") return null
        // The parsed form is cached for the request, so the handler reads it again without the body.
        return request.form().field(properties.formField)
    }

    private companion object {
        val SAFE_METHODS = setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.TRACE, HttpMethod.QUERY)
    }
}

/**
 * The CSRF token of the current request. Creates a token if the client has none.
 * Put it into a page, for example as a hidden `_csrf` form field or a `meta` tag. Throws if [CsrfFilter] is not registered.
 */
public suspend fun currentCsrfToken(): String =
    (currentRequestContextOrNull()?.get(CSRF_SCOPE_KEY) as? CsrfScope
        ?: error("No CSRF token is available. Set vaxcer.csrf.enabled = true and call this function while a request is handled")).token()

internal const val CSRF_SCOPE_KEY = "org.vaxcer.security.csrf"

private fun segments(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }

// A token has the same format as a session ID: 256 random bits.
private fun isToken(value: String): Boolean = Session.isSessionId(value)

internal class CsrfScope(private val properties: CsrfProperties, private val cookieToken: String?) {
    /** A token created in this request for [CsrfTokenStore.COOKIE]. The filter sends it in a cookie. */
    @Volatile
    var issued: String? = null
        private set

    /** True if the filter checked the token of this request. */
    @Volatile
    var verified: Boolean = false

    /** True if the handler asked for the token. */
    @Volatile
    var used: Boolean = false
        private set

    suspend fun expected(): String? = when (properties.tokenStore) {
        CsrfTokenStore.SESSION -> currentSessionOrNull()?.get(CSRF_SCOPE_KEY)
        CsrfTokenStore.COOKIE -> cookieToken
    }

    private val mutex = Mutex()

    @Volatile
    private var current: String? = null

    /** Creates the token at most once per request, so that coroutines that render forms in parallel share one token. */
    suspend fun token(): String {
        used = true
        current?.let { return it }
        return mutex.withLock {
            current ?: when (properties.tokenStore) {
                CsrfTokenStore.SESSION -> {
                    val session = currentSession()
                    session[CSRF_SCOPE_KEY] ?: Session.newSessionId().also { session[CSRF_SCOPE_KEY] = it }
                }
                CsrfTokenStore.COOKIE -> cookieToken ?: Session.newSessionId().also { issued = it }
            }.also { current = it }
        }
    }
}
