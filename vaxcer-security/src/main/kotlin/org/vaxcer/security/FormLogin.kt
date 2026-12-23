package org.vaxcer.security

import org.vaxcer.runtime.blocking
import org.vaxcer.runtime.currentRequestContext
import org.vaxcer.web.http.HttpHeader
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.StandardHttpStatus
import org.vaxcer.web.http.form
import org.vaxcer.web.routing.Route
import org.vaxcer.web.routing.RouteAccess
import org.vaxcer.web.routing.RouteContributor
import org.vaxcer.web.routing.RoutesBuilder
import java.net.URLDecoder
import java.net.URLEncoder

/** A user who can sign in with a password. [principal] becomes the identity of the session. */
public class UserDetails(
    public val principal: SecurityPrincipal,
    /** The hash that [PasswordEncoder.encode] returned. */
    public val passwordHash: String,
) {
    init {
        require(principal.subject.isNotBlank()) { "The subject of a user must not be blank" }
    }

    /** Leaves out the password hash, so that logs do not contain it. */
    override fun toString(): String = "UserDetails(principal=$principal)"
}

/** Finds users for form login. Register a Vaxel of this type when `vaxcer.form-login.enabled` is true. */
public fun interface UserDetailsService {
    /** Returns the user, or null if the user does not exist or must not sign in. */
    public suspend fun findByUsername(username: String): UserDetails?
}

/**
 * Settings under `vaxcer.form-login`.
 *
 * ```toml
 * [vaxcer.form-login]
 * enabled = true
 * login-page = "/login"
 *
 * [[vaxcer.form-login.routes]]
 * method = "GET"
 * path = "/admin"
 * access = "REQUIRE"
 * roles = ["admin"]
 * ```
 */
public data class FormLoginProperties(
    /** The path of the application's login page. Anyone can open it. */
    val loginPage: String = "/login",
    /** The `POST` path that checks the `username` and `password` form fields. */
    val processingPath: String = "/login",
    /** The `POST` path that signs the user out. */
    val logoutPath: String = "/logout",
    /** Where to go after sign-in if the user did not open a protected page first. */
    val defaultTarget: String = "/",
    /** Access policies by registered method and path pattern. */
    val routes: List<SecurityRule> = emptyList(),
) {
    init {
        require(listOf(loginPage, processingPath, logoutPath, defaultTarget).all(::isLocalTarget)) {
            "vaxcer.form-login paths must start with a single '/'"
        }
        require(listOf(loginPage, processingPath, logoutPath).none { '?' in it }) {
            "vaxcer.form-login.login-page, processing-path, and logout-path must not contain a query string"
        }
        require(processingPath != logoutPath) { "vaxcer.form-login.processing-path and logout-path must be different" }
    }
}

/**
 * Signs users in with a user name and a password, and applies the access policies to the user in the session.
 * Routes without a policy deny access. Requires a [SessionFilter] and a [CsrfFilter].
 *
 * A browser that opens a protected page without a session goes to the login page, and back to that page after sign-in.
 * Other clients get `401 Unauthorized`.
 *
 * `runVaxcer` registers this policy when `vaxcer.form-login.enabled` is true. With the `vaxcer { }` builder, set `routeAccess`,
 * then call [register] and [afterRoutesRegistered] in the last `routes { }` block. The builder does not call them.
 */
public class FormLoginRouteAccess(
    private val properties: FormLoginProperties,
    private val users: UserDetailsService,
    private val passwords: PasswordEncoder = BCryptPasswordEncoder(),
) : RouteAccess, RouteContributor {
    private val rules = AccessRules(properties.routes)
    private val unknownUserHash by lazy { passwords.encode("unknown user") }

    override fun register(routes: RoutesBuilder) {
        rules.register(routes)
        routes.post(properties.processingPath, handler = ::signIn)
        routes.post(properties.logoutPath, handler = ::signOut)
    }

    override fun afterRoutesRegistered(): Unit = rules.afterRoutesRegistered()

    override suspend fun authorize(request: HttpRequest, route: Route): HttpResponse? {
        if (isLoginRoute(route)) return null
        val rule = rules.ruleFor(route)
        if (rule?.access == AccessMode.PUBLIC) return null
        val principal = currentSessionOrNull()?.get(PRINCIPAL_KEY)?.let(::decodePrincipal) ?: return requireSignIn(request)
        if (rule == null || !rule.permits(principal)) return HttpResponse.status(HttpStatus.FORBIDDEN)
        currentRequestContext()[PRINCIPAL_KEY] = principal
        return null
    }

    private fun isLoginRoute(route: Route): Boolean = when (route.method) {
        HttpMethod.GET -> samePath(route.pattern.raw, properties.loginPage)
        HttpMethod.POST -> samePath(route.pattern.raw, properties.processingPath) || samePath(route.pattern.raw, properties.logoutPath)
        else -> false
    }

    /** Ignores empty segments as the router does, so `/login/` and `/login` are the same page. */
    private fun samePath(a: String, b: String): Boolean = segments(a) == segments(b)

    private fun segments(path: String): List<String> = path.split('/').filter(String::isNotEmpty)

    private suspend fun requireSignIn(request: HttpRequest): HttpResponse {
        // Browsers accept HTML when they open a page. Scripts need a status, not a login page.
        if (!acceptsHtml(request.headers.getAll(HttpHeader.ACCEPT))) return HttpResponse.status(HttpStatus.UNAUTHORIZED)
        val target = request.pathAndQuery()
        if (request.method == HttpMethod.GET && isLocalTarget(target)) currentSession()[TARGET_KEY] = target
        return seeOther(properties.loginPage)
    }

    private suspend fun signIn(request: HttpRequest): HttpResponse {
        requireCsrfCheck()
        val form = request.form()
        val principal = authenticate(form.field("username").orEmpty(), form.field("password").orEmpty())
            ?: return seeOther("${properties.loginPage}?error")
        val session = currentSession()
        // An attacker who set the session ID before sign-in also knows its CSRF token. Replace both.
        session.rotateId()
        session.remove(CSRF_SCOPE_KEY)
        session[PRINCIPAL_KEY] = encodePrincipal(principal)
        return seeOther(session.remove(TARGET_KEY) ?: properties.defaultTarget)
    }

    private suspend fun signOut(@Suppress("UNUSED_PARAMETER") request: HttpRequest): HttpResponse {
        requireCsrfCheck()
        currentSessionOrNull()?.invalidate()
        return seeOther(properties.loginPage)
    }

    private suspend fun authenticate(username: String, password: String): SecurityPrincipal? {
        val user = users.findByUsername(username)
        // Hash for an unknown user too, so that the response time does not show which users exist.
        val matches = blocking {
            val fallback = unknownUserHash // Create it for every user, because the first call takes longer.
            passwords.matches(password, user?.passwordHash ?: fallback)
        }
        return user?.principal?.takeIf { matches }
    }

    private suspend fun requireCsrfCheck() = check((currentRequestContext()[CSRF_SCOPE_KEY] as? CsrfScope)?.verified == true) {
        "Form login requires CSRF protection. Set vaxcer.csrf.enabled = true and remove the login and logout paths from vaxcer.csrf.ignored-paths"
    }

    private fun seeOther(location: String) = HttpResponse(StandardHttpStatus.SEE_OTHER.httpStatus, HttpHeaders.of(HttpHeaders.LOCATION to location))

    private companion object {
        const val TARGET_KEY = "org.vaxcer.security.form-login.target"
    }
}

/** True if a `text/html` range has a quality above 0 (RFC 9110 12.4.2). Ignores wildcards, because scripts send them by default. */
internal fun acceptsHtml(accept: List<String>): Boolean = accept.flatMap { it.split(',') }.any { range ->
    val parts = range.split(';').map(String::trim)
    val weight = parts.drop(1).firstOrNull { it.startsWith("q=", ignoreCase = true) }?.drop(2)
    parts.first().equals("text/html", ignoreCase = true) && (weight == null || (weight.toDoubleOrNull() ?: 0.0) > 0)
}

/** True for a path on this origin. Browsers read `//host` and `/\host` as another host. */
internal fun isLocalTarget(target: String): Boolean =
    target.startsWith("/") && target.getOrNull(1) != '/' && target.getOrNull(1) != '\\' && target.none { it <= ' ' || it == '\u007f' }

private fun HttpRequest.pathAndQuery(): String {
    if (queryParameters.isEmpty()) return path
    return queryParameters.entries.joinToString("&", "$path?") { (name, values) ->
        values.joinToString("&") { "${urlEncode(name)}=${urlEncode(it)}" }
    }
}

/** Encodes the subject, scopes, and roles. URL encoding escapes the separators. */
private fun encodePrincipal(principal: SecurityPrincipal): String =
    listOf(setOf(principal.subject), principal.scopes, principal.roles).joinToString("&") { it.joinToString(",", transform = ::urlEncode) }

private fun decodePrincipal(value: String): SecurityPrincipal {
    val (subject, scopes, roles) = value.split('&').map { part ->
        part.split(',').filter(String::isNotEmpty).map { URLDecoder.decode(it, Charsets.UTF_8) }
    }
    return SecurityPrincipal(subject.single(), scopes.toSet(), roles.toSet())
}

private fun urlEncode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
