package org.vaxcer.openapi

import org.vaxcer.security.AccessMode
import org.vaxcer.security.AccessPolicy
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.mvc.ControllerRegistrar
import org.vaxcer.web.routing.Router
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SecurityAnnotationsTest {
    @Test
    fun `when a route has a PUBLIC access policy and no configured rule then the document marks it public`() {
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec()).register(Catalog())

        assertEquals(setOf("GET /catalog"), publicAnnotatedRoutes(routes, configured = setOf("GET /catalog/featured")))
    }

    @Controller
    @AccessPolicy(AccessMode.PUBLIC)
    class Catalog {
        @GetMapping("/catalog")
        fun list() = "all"

        // A configured rule replaces the class annotation.
        @GetMapping("/catalog/featured")
        fun featured() = "featured"

        @PostMapping("/catalog")
        @AccessPolicy(AccessMode.AUTHENTICATED)
        fun create() = "created"
    }
}
