package org.vaxcer.web.client

import kotlin.test.Test
import kotlin.test.assertEquals

class ClientRequestTest {
    private fun url(path: String) = WebClient.create("https://example.test").use { it.get(path).query("page", 2).url }

    @Test
    fun `default headers ignore case and each client and request keeps its own values`() {
        WebClient.create().use { owner ->
            val first = owner.withHeader("X-Tenant", "first")
            val second = first.withHeader("x-tenant", "second")
            val third = second.withHeader("X-Tenant", "third")
            val request = third.get("/")
            assertEquals(listOf("third"), request.headers.getAll("x-tenant"))
            request.header("X-TENANT", "override")
            assertEquals("override", request.headerValue("X-Tenant"))
            assertEquals("third", third.get("/").headerValue("X-Tenant"))
            assertEquals("second", second.get("/").headerValue("X-Tenant"))
            assertEquals("first", first.get("/").headerValue("X-Tenant"))
            assertEquals(null, owner.get("/").headerValue("X-Tenant"))
        }
    }

    @Test
    fun `when the URL has a fragment then query parameters go before the fragment`() {
        val url = url("/orders#items")
        assertEquals("https://example.test/orders?page=2#items", url.toString())
        assertEquals("items", url.rawFragment)
    }

    @Test
    fun `when the URL has a query and a fragment then parameters join the query before the fragment`() {
        val url = url("/orders?sort=asc#items")
        assertEquals("https://example.test/orders?sort=asc&page=2#items", url.toString())
        assertEquals("items", url.rawFragment)
    }

    @Test
    fun `when the URL has no fragment then parameters are appended to the end`() {
        assertEquals("https://example.test/orders?page=2", url("/orders").toString())
    }
}
