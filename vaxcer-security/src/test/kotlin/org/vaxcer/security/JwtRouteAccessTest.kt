package org.vaxcer.security

import org.vaxcer.runtime.RequestContext
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.mvc.ControllerRegistrar
import org.vaxcer.web.mvc.LookupResource
import org.vaxcer.web.routing.Route
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.routes
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class JwtRouteAccessTest {
    private val route = Router().add(HttpMethod.GET, "/users/{id}") { error("the route handler should not run") }
    private val principal = SecurityPrincipal("alice", setOf("read"), setOf("user"))
    private val request = object : HttpRequest {
        override val method = HttpMethod.HEAD
        override val path = "/users/1"
        override val headers = HttpHeaders()
        override val queryParameters = emptyMap<String, List<String>>()
        override val pathVariables = mapOf("id" to "1")
        override val body = byteArrayOf()
    }

    private val required = SecurityRule(HttpMethod.GET, "/users/{id}", AccessMode.REQUIRE, setOf("read"), setOf("user"))

    @Test
    fun `an exact protocol rule authenticates the caller in the request context`() = runBlocking(RequestContext("rpc")) {
        val rule = required.copy(method = HttpMethod.POST, path = "/demo.Echo/Say")
        val policy = JwtRouteAccess(listOf(rule)) { principal }
        val headers = listOf("Bearer token")

        assertEquals(401, policy.authorize(rule.method, rule.path, headers + headers)?.code)
        assertEquals(403, policy.authorize(HttpMethod.GET, rule.path, headers)?.code)
        assertEquals(403, policy.authorize(rule.method, "/demo.Echo/Other", headers)?.code)
        assertNull(currentPrincipalOrNull())
        assertNull(policy.authorize(rule.method, rule.path, headers))
        assertEquals(principal, currentPrincipalOrNull())
    }

    @Test
    fun `when the token grants the required scopes and roles then the principal becomes available`() = runBlocking(RequestContext("test")) {
        val policy = JwtRouteAccess(listOf(required)) { principal }
        request.headers["Authorization"] = "Bearer token"

        assertNull(policy.authorize(request, route))
        assertEquals(principal, currentPrincipalOrNull())
    }

    @Test
    fun `when any required scope or role is missing then access is forbidden`() = runBlocking(RequestContext("test")) {
        request.headers["Authorization"] = "Bearer token"
        val restrictions = listOf(required.copy(scopes = setOf("read", "write")), required.copy(roles = setOf("user", "admin")))
        for (rule in restrictions) {
            val policy = JwtRouteAccess(listOf(rule)) { principal }
            assertEquals(403, policy.authorize(request, route)?.status?.code)
            assertNull(currentPrincipalOrNull())
        }
    }

    @Test
    fun `when a protected request has no token then it receives a bearer challenge`() = runBlocking {
        val policy = JwtRouteAccess(listOf(required)) { error("Unexpected token verification") }
        val response = policy.authorize(request, route)

        assertEquals(401, response?.status?.code)
        assertEquals("Bearer", response?.headers?.get("WWW-Authenticate"))
    }

    @Test
    fun `when a verified request has no matching policy then access is forbidden`() = runBlocking {
        val policy = JwtRouteAccess(emptyList()) { principal }
        val inherited = controllerRoute(ReadOnlyUsers())
        assertEquals(401, policy.authorize(request, inherited)?.status?.code)
        request.headers["Authorization"] = "Bearer token"

        assertEquals(403, policy.authorize(request, route)?.status?.code)
        assertEquals(403, policy.authorize(request, inherited)?.status?.code)
    }

    @Test
    fun `when two authorization headers are present then token verification is skipped`() = runBlocking {
        val policy = JwtRouteAccess(listOf(required)) { error("Unexpected token verification") }
        request.headers.add("Authorization", "Bearer token")
        request.headers.add("Authorization", "Bearer other")

        assertEquals(401, policy.authorize(request, route)?.status?.code)
    }

    @Test
    fun `when a route is public then access is granted without verifying a token`() = runBlocking {
        val open = SecurityRule(HttpMethod.GET, "/users/{id}", AccessMode.PUBLIC)
        val policy = JwtRouteAccess(listOf(open)) { error("Unexpected token verification") }

        assertNull(policy.authorize(request, route))
    }

    @Test
    fun `when a rule requires access then it must name at least one permission`() {
        assertFailsWith<IllegalArgumentException> { SecurityRule(HttpMethod.GET, "/x", AccessMode.REQUIRE) }
    }

    @Test
    fun `when two policies name the same route then policy creation fails`() {
        assertFailsWith<IllegalArgumentException> { JwtRouteAccess(listOf(required, required)) { principal } }
    }

    @Test
    fun `when a controller function has an access policy then it applies without a configured rule`() = runBlocking(RequestContext("test")) {
        val annotated = controllerRoute(AnnotatedUsers())
        request.headers["Authorization"] = "Bearer token"

        assertNull(JwtRouteAccess(emptyList()) { principal }.authorize(request, annotated))
        assertEquals(403, JwtRouteAccess(emptyList()) { principal.copy(roles = emptySet()) }.authorize(request, annotated)?.status?.code)
    }

    @Test
    fun `when a configured rule and an annotation name the same route then the configured rule wins`() = runBlocking {
        val annotated = controllerRoute(AnnotatedUsers())
        val open = SecurityRule(HttpMethod.GET, "/users/{id}", AccessMode.PUBLIC)

        assertNull(JwtRouteAccess(listOf(open)) { error("Unexpected token verification") }.authorize(request, annotated))
    }

    @Test
    fun `when an annotation requires access without a permission then route registration fails`() {
        val router = Router()
        ControllerRegistrar(router, KotlinxJsonCodec()).register(InvalidUsers())
        val policy = JwtRouteAccess(emptyList()) { principal }
        router.routes(policy::register)

        val failure = assertFailsWith<IllegalStateException> { policy.afterRoutesRegistered() }
        assertEquals(true, failure.message?.contains("InvalidUsers.find()"))
    }

    private fun controllerRoute(controller: Any): Route =
        ControllerRegistrar(Router(), KotlinxJsonCodec()).register(controller).single()

    @Controller
    @AccessPolicy(AccessMode.AUTHENTICATED)
    class AnnotatedUsers {
        @GetMapping("/users/{id}")
        @AccessPolicy(AccessMode.REQUIRE, roles = ["user"])
        fun find(@PathVariable("id") id: String) = id
    }

    @Controller
    @RequestMapping("/users")
    class ReadOnlyUsers : LookupResource<Long, String> {
        override val findItem: suspend (Long) -> String? = { error("the service should not run") }
    }

    @Controller
    class InvalidUsers {
        @GetMapping("/users/{id}")
        @AccessPolicy(AccessMode.REQUIRE)
        fun find(@PathVariable("id") id: String) = id
    }
}
