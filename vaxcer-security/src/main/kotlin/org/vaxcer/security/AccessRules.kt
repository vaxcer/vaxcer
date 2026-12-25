package org.vaxcer.security

import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.routing.Route
import org.vaxcer.web.routing.RouteContributor
import org.vaxcer.web.routing.RoutesBuilder
import java.util.concurrent.ConcurrentHashMap

/** Finds the access policy of a route. A configured rule takes precedence over the route's [AccessPolicy] annotation. */
internal class AccessRules(rules: List<SecurityRule>) : RouteContributor {
    private val rules = rules.associateBy { it.method to it.path }.also {
        require(it.size == rules.size) { "Multiple access policies specify the same HTTP method and route path" }
    }
    private val resolved = ConcurrentHashMap<Route, ResolvedRule>()
    private var registeredRoutes: RoutesBuilder? = null

    override fun register(routes: RoutesBuilder) {
        registeredRoutes = routes
    }

    /** Checks every [AccessPolicy] annotation before the server binds, so that an invalid policy fails startup. */
    override fun afterRoutesRegistered() {
        registeredRoutes?.registeredRoutes?.forEach(::ruleFor)
    }

    fun configured(method: HttpMethod, path: String): SecurityRule? = rules[method to path]

    fun ruleFor(route: Route): SecurityRule? = resolved.computeIfAbsent(route) {
        val configured = rules[route.method to route.pattern.raw]
        val info = route.handler.handlerInfo
        val annotation = if (configured == null) info?.findAnnotation<AccessPolicy>() else null
        ResolvedRule(configured ?: annotation?.let {
            try {
                SecurityRule(route.method, route.pattern.raw, it.access, it.scopes.toSet(), it.roles.toSet())
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException("@AccessPolicy on $info is invalid: ${e.message}", e)
            }
        })
    }.rule

    private class ResolvedRule(val rule: SecurityRule?)
}

internal fun SecurityRule.permits(principal: SecurityPrincipal): Boolean =
    principal.scopes.containsAll(scopes) && principal.roles.containsAll(roles)
