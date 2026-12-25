package org.vaxcer.security

import org.vaxcer.runtime.RequestContext
import org.vaxcer.web.WebHandler
import org.vaxcer.web.error.DefaultErrorHandler
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.json.JacksonJsonCodec
import org.vaxcer.web.json.defaultJsonMapper
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.routes
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.net.URLEncoder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FormLoginTest {
    private val hashed = ArrayList<String>()
    private val passwords = object : PasswordEncoder {
        override fun encode(password: String) = "hash:$password"
        override fun matches(password: String, hash: String): Boolean {
            assertNotSame(testThread, Thread.currentThread(), "Hashing must not run on the caller's thread")
            hashed += hash
            return hash == encode(password)
        }
    }
    private val testThread = Thread.currentThread()
    private val alice = SecurityPrincipal("alice, & co", setOf("read"), setOf("admin", "team a"))
    private val users = UserDetailsService { name ->
        when (name) {
            "alice" -> UserDetails(alice, "hash:secret")
            "bob" -> UserDetails(SecurityPrincipal("bob", emptySet(), emptySet()), "hash:secret")
            else -> null
        }
    }
    private val store = InMemorySessionStore()

    private fun app(csrf: CsrfProperties = CsrfProperties(), loginPage: String = "/login"): WebHandler {
        val access = FormLoginRouteAccess(
            FormLoginProperties(
                loginPage = loginPage,
                routes = listOf(
                    SecurityRule(HttpMethod.GET, "/", AccessMode.PUBLIC),
                    SecurityRule(HttpMethod.GET, "/me", AccessMode.AUTHENTICATED),
                    SecurityRule(HttpMethod.POST, "/me", AccessMode.AUTHENTICATED),
                    SecurityRule(HttpMethod.GET, "/admin", AccessMode.REQUIRE, scopes = setOf("read"), roles = setOf("admin")),
                ),
            ),
            users,
            passwords,
        )
        val router = Router().routes {
            for (path in listOf("/", "/me", "/admin", "/no-policy")) get(path) { HttpResponse.ok(currentPrincipalOrNull()?.subject ?: "anonymous") }
            post("/me") { HttpResponse.ok("changed") }
            get("/login") { HttpResponse.ok(currentCsrfToken()) }
            access.register(this)
        }
        access.afterRoutesRegistered()
        val filters = listOf(SessionFilter(SessionProperties(), store), CsrfFilter(csrf))
        return WebHandler(router, DefaultErrorHandler(JacksonJsonCodec(defaultJsonMapper())), filters, access)
    }

    /** A browser that keeps the session cookie. */
    private inner class Browser(private val app: WebHandler = app(), private val accept: String = "text/html,*/*;q=0.8") {
        var cookie: String? = null

        fun send(method: HttpMethod, path: String, query: Map<String, List<String>> = emptyMap(), form: Map<String, String>? = null): HttpResponse {
            val request = object : HttpRequest {
                override val method = method
                override val path = path
                override val headers = HttpHeaders.of("Accept" to accept).also { headers ->
                    cookie?.let { headers["Cookie"] = it }
                    if (form != null) headers["Content-Type"] = "application/x-www-form-urlencoded"
                }
                override val queryParameters = query
                override val pathVariables = emptyMap<String, String>()
                override val body = form.orEmpty().entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }.toByteArray()
            }
            val response = runBlocking(RequestContext("test")) { app.handle(request) }
            response.headers["Set-Cookie"]?.let { cookie = it.substringBefore(';').takeUnless { pair -> pair.endsWith("=") } }
            return response
        }

        fun token(): String = send(HttpMethod.GET, "/login").text()

        fun signIn(username: String, password: String): HttpResponse =
            send(HttpMethod.POST, "/login", form = mapOf("username" to username, "password" to password, "_csrf" to token()))
    }

    private fun HttpResponse.text() = body.decodeToString()

    private fun assertRedirect(location: String, response: HttpResponse) {
        assertEquals(303, response.status.code)
        assertEquals(location, response.headers["Location"])
    }

    @Test
    fun `sign-in returns to the requested page with a new session ID and CSRF token`() {
        val browser = Browser()
        assertRedirect("/login", browser.send(HttpMethod.GET, "/admin", mapOf("tab" to listOf("a b", "c&d"))))
        val oldToken = browser.token()
        val oldCookie = browser.cookie!!

        assertRedirect("/admin?tab=a+b&tab=c%26d", browser.signIn("alice", "secret"))

        assertNotEquals(oldCookie, browser.cookie)
        assertNull(runBlocking { store.load(oldCookie.substringAfter('=')) })
        assertEquals(alice.subject, browser.send(HttpMethod.GET, "/admin").text())
        assertEquals(403, browser.send(HttpMethod.POST, "/me", form = mapOf("_csrf" to oldToken)).status.code)
        assertEquals("changed", browser.send(HttpMethod.POST, "/me", form = mapOf("_csrf" to browser.token())).text())
        assertRedirect("/", browser.signIn("alice", "secret"))
    }

    @Test
    fun `a wrong password and an unknown user get the same response after one hash check`() {
        for (username in listOf("alice", "nobody", "")) {
            hashed.clear()
            val browser = Browser()

            assertRedirect("/login?error", browser.signIn(username, "wrong"))

            assertEquals(1, hashed.size)
            assertRedirect("/login", browser.send(HttpMethod.GET, "/me"))
        }
        assertRedirect("/login?error", Browser().signIn("nobody", "unknown user"))
    }

    @Test
    fun `access policies apply to the user in the session`() {
        val anonymous = Browser()
        assertEquals("anonymous", anonymous.send(HttpMethod.GET, "/").text())
        assertNull(anonymous.cookie)

        val bob = Browser().apply { signIn("bob", "secret") }
        assertEquals("bob", bob.send(HttpMethod.GET, "/me").text())
        assertEquals(403, bob.send(HttpMethod.GET, "/admin").status.code)
        assertEquals(403, bob.send(HttpMethod.GET, "/no-policy").status.code)
    }

    @Test
    fun `a client that does not accept HTML gets 401 and no session`() {
        val client = Browser(accept = "application/json")

        assertEquals(401, client.send(HttpMethod.GET, "/me").status.code)
        assertNull(client.cookie)
    }

    @Test
    fun `only a text-html range with a positive quality accepts HTML`() {
        for (accept in listOf("text/html", "TEXT/HTML;q=0.1", "application/json, text/html;level=1")) assertTrue(acceptsHtml(listOf(accept)), accept)
        for (accept in listOf("application/json, text/html;q=0", "text/html; Q=0.000", "*/*", "application/x+text/html")) {
            assertFalse(acceptsHtml(listOf(accept)), accept)
        }
    }

    @Test
    fun `a trailing slash in the login page setting does not cause a redirect loop`() {
        val browser = Browser(app(loginPage = "/login/"))

        assertRedirect("/login/", browser.send(HttpMethod.GET, "/me"))
        assertEquals(200, browser.send(HttpMethod.GET, "/login/").status.code)
    }

    @Test
    fun `sign-out deletes the session`() {
        val browser = Browser().apply { signIn("alice", "secret") }
        val sessionId = browser.cookie!!.substringAfter('=')

        assertRedirect("/login", browser.send(HttpMethod.POST, "/logout", form = mapOf("_csrf" to browser.token())))

        assertNull(browser.cookie)
        assertNull(runBlocking { store.load(sessionId) })
    }

    @Test
    fun `sign-in and sign-out fail without a CSRF check`() {
        val credentials = mapOf("username" to "alice", "password" to "secret")
        for (path in listOf("/login", "/logout")) {
            assertEquals(403, Browser().send(HttpMethod.POST, path, form = credentials).status.code)
            val unchecked = Browser(app(CsrfProperties(ignoredPaths = listOf(path))))
            assertEquals(500, unchecked.send(HttpMethod.POST, path, form = credentials).status.code)
        }
        assertTrue(hashed.isEmpty())
    }

    @Test
    fun `a redirect target must stay on this origin`() {
        for (target in listOf("/", "/admin?next=//a", "/a//b")) assertTrue(isLocalTarget(target), target)
        for (target in listOf("", "admin", "//evil.example", "/\\evil.example", "https://evil.example", "/a\r\nSet-Cookie: x", "/\t/evil.example")) {
            assertFalse(isLocalTarget(target), target)
        }
        assertFailsWith<IllegalArgumentException> { FormLoginProperties(defaultTarget = "//evil.example") }
    }

    @Test
    fun `a path that becomes a route must not contain a query string`() {
        assertFailsWith<IllegalArgumentException> { FormLoginProperties(loginPage = "/login?a") }
        assertFailsWith<IllegalArgumentException> { FormLoginProperties(processingPath = "/submit?view=form") }
        assertFailsWith<IllegalArgumentException> { FormLoginProperties(logoutPath = "/logout?a") }
    }
}
