package org.vaxcer.security

import org.vaxcer.runtime.currentRequestContext
import org.vaxcer.runtime.currentRequestContextOrNull
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.routing.Route
import org.vaxcer.web.routing.RouteAccess
import org.vaxcer.web.routing.RouteContributor
import org.vaxcer.web.routing.RoutesBuilder

/** User identity from a verified token or from a session that form login created. */
public data class SecurityPrincipal(val subject: String, val scopes: Set<String>, val roles: Set<String>)

internal const val PRINCIPAL_KEY = "org.vaxcer.security.principal"

/** Authentication details for the current request, or null on public routes and outside a request. */
public suspend fun currentPrincipalOrNull(): SecurityPrincipal? =
    currentRequestContextOrNull()?.get(PRINCIPAL_KEY) as? SecurityPrincipal

/**
 * Looks up the access policy by the matched route's registered method and path, then by its [AccessPolicy] annotation.
 * Routes without a policy deny access.
 */
public class JwtRouteAccess internal constructor(
    rules: List<SecurityRule>,
    private val verify: suspend (String) -> SecurityPrincipal?,
) : RouteAccess, RouteContributor {
    public constructor(properties: SecurityProperties) : this(properties.routes, JwtVerifier(properties)::verify)

    private val rules = AccessRules(rules)

    override fun register(routes: RoutesBuilder): Unit = rules.register(routes)

    override fun afterRoutesRegistered(): Unit = rules.afterRoutesRegistered()

    override suspend fun authorize(request: HttpRequest, route: Route): HttpResponse? =
        authorize(rules.ruleFor(route), request.headers.getAll("Authorization"))

    /** Apply an exact configured rule to a protocol endpoint and store the principal in its request context. */
    public suspend fun authorize(method: HttpMethod, path: String, authorization: List<String>): HttpStatus? =
        authorize(rules.configured(method, path), authorization)?.status

    private suspend fun authorize(rule: SecurityRule?, headers: List<String>): HttpResponse? {
        if (rule?.access == AccessMode.PUBLIC) return null
        if (headers.isEmpty()) return challenge(HttpStatus.UNAUTHORIZED, "Bearer")
        val token = headers.singleOrNull()?.let { BEARER.matchEntire(it)?.groupValues?.get(1) }
        val principal = token?.let { verify(it) } ?: return challenge(HttpStatus.UNAUTHORIZED, "Bearer error=\"invalid_token\"")
        if (rule == null || !rule.permits(principal)) {
            return challenge(HttpStatus.FORBIDDEN, "Bearer error=\"insufficient_scope\"")
        }
        currentRequestContext()[PRINCIPAL_KEY] = principal
        return null
    }

    private fun challenge(status: HttpStatus, value: String): HttpResponse =
        HttpResponse(status, HttpHeaders.of("WWW-Authenticate" to value))

    private companion object {
        val BEARER = Regex("""Bearer +([^\s,]+)""", RegexOption.IGNORE_CASE)
    }
}
