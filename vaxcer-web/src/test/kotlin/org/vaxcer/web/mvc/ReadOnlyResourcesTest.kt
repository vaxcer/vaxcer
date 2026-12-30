package org.vaxcer.web.mvc

import io.mockk.every
import io.mockk.mockk
import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.openapi.OpenApiGenerator
import org.vaxcer.security.AccessMode
import org.vaxcer.security.AccessPolicy
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.Route
import org.vaxcer.web.routing.Router
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReadOnlyResourcesTest {
    @Serializable
    data class Book(val id: Long, val title: String)

    class BookService {
        val pages = mutableListOf<PageRequest>()
        private val book = Book(7, "Dune")

        suspend fun list(page: PageRequest): List<Book> {
            pages += page
            return listOf(book)
        }

        suspend fun find(id: Long): Book? = book.takeIf { it.id == id }
    }

    @Controller
    @RequestMapping("/books")
    @AccessPolicy(AccessMode.AUTHENTICATED)
    class Books(service: BookService) : ListResource<Book>, LookupResource<Long, Book> {
        override val listItems = service::list
        override val findItem = service::find
    }

    @RequestMapping("/books")
    class ListWithManualLookup : ListResource<Book> {
        override val listItems: suspend (PageRequest) -> List<Book> = { emptyList() }

        @GetMapping("/{isbn}")
        fun byIsbn(@PathVariable isbn: String): String = isbn
    }

    @RequestMapping("/books")
    class LookupOnly : LookupResource<Long, Book> {
        override val findItem: suspend (Long) -> Book? = { null }
    }

    @RequestMapping("/books")
    class ManualLookup {
        @GetMapping("/{id}")
        fun byId(@PathVariable id: Long): Book = Book(id, "Dune")
    }

    private fun register(controller: Any): Map<String, Route> =
        ControllerRegistrar(Router(), KotlinxJsonCodec()).register(controller).associateBy { "${it.method} ${it.pattern.raw}" }

    private fun Map<*, *>.at(vararg keys: String): Any? = keys.fold(this as Any?) { node, key -> (node as Map<*, *>)[key] }

    @Test
    fun `when a controller implements both interfaces then the document describes the DTO, page limit, ID, and 404`() {
        val document = OpenApiGenerator().generate(register(Books(BookService())).values.toList())
        val list = document.at("paths", "/books", "get") as Map<*, *>
        val find = document.at("paths", "/books/{id}", "get") as Map<*, *>
        val book = mapOf("\$ref" to "#/components/schemas/Book")

        assertEquals(mapOf("type" to "array", "items" to book), list.at("responses", "200", "content", "application/json", "schema"))
        assertEquals(book, find.at("responses", "200", "content", "application/json", "schema"))
        assertEquals(
            mapOf("id" to mapOf("type" to "integer", "format" to "int64"), "title" to mapOf("type" to "string")),
            document.at("components", "schemas", "Book", "properties"),
        )
        assertEquals("Resource not found", find.at("responses", "404", "description"))

        val size = (list["parameters"] as List<*>).map { it as Map<*, *> }.single { it["name"] == "size" }
        assertEquals(100, size.at("schema", "maximum"))
        val id = (find["parameters"] as List<*>).single() as Map<*, *>
        assertEquals(listOf<Any?>("id", "path", "integer"), listOf(id["name"], id["in"], id.at("schema", "type")))
    }

    @Test
    fun `when a controller has a class access policy then the inherited handlers keep it`() {
        val policies = register(Books(BookService())).mapValues { (_, route) -> route.handler.handlerInfo?.findAnnotation<AccessPolicy>()?.access }
        assertEquals(mapOf<String, AccessMode?>("GET /books" to AccessMode.AUTHENTICATED, "GET /books/{id}" to AccessMode.AUTHENTICATED), policies)
    }

    @Test
    fun `when a resource and a manual controller map the same operation then registration reports its method and path`() {
        val registrar = ControllerRegistrar(Router(), KotlinxJsonCodec())
        registrar.register(LookupOnly())
        val error = assertFailsWith<IllegalStateException> { registrar.register(ManualLookup()) }
        assertContains(error.message.orEmpty(), "Route already registered: GET /books/{id}")
    }

    @Test
    fun `when inherited handlers run then the service receives the page and the converted ID`() = runTest {
        val service = BookService()
        val routes = register(Books(service))
        assertEquals(setOf("GET /books", "GET /books/{id}"), routes.keys)

        val listRequest = mockk<HttpRequest> { every { queryParameter(any()) } returns null }
        val listed = routes.getValue("GET /books").handler.handle(listRequest)
        assertEquals("""[{"id":7,"title":"Dune"}]""", listed.body.decodeToString())
        assertEquals(listOf(PageRequest(0, 20)), service.pages)

        val findRequest = mockk<HttpRequest> { every { pathVariables } returns mapOf("id" to "7") }
        val found = routes.getValue("GET /books/{id}").handler.handle(findRequest)
        assertEquals("""{"id":7,"title":"Dune"}""", found.body.decodeToString())
    }

    @Test
    fun `when the page size exceeds the default limit then binding fails before the service runs`() = runTest {
        val service = BookService()
        val request = mockk<HttpRequest> {
            every { queryParameter(any()) } returns null
            every { queryParameter("size") } returns "101"
        }
        assertFailsWith<BindingException> { register(Books(service)).getValue("GET /books").handler.handle(request) }
        assertEquals(emptyList<PageRequest>(), service.pages)
    }

    @Test
    fun `when the service returns null then the lookup fails with 404`() = runTest {
        val error = assertFailsWith<ResponseStatusException> { Books(BookService()).find(8) }
        assertEquals(HttpStatus.NOT_FOUND, error.status)
    }

    @Test
    fun `when a controller implements one interface then only its route is added to the manual handlers`() {
        assertEquals(setOf("GET /books", "GET /books/{isbn}"), register(ListWithManualLookup()).keys)
        assertEquals(setOf("GET /books/{id}"), register(LookupOnly()).keys)
    }
}
