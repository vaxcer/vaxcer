package org.vaxcer.openapi

import org.vaxcer.core.pagination.PageRequest
import org.vaxcer.web.annotation.CookieValue
import org.vaxcer.web.annotation.FormField
import org.vaxcer.web.annotation.Pagination
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RateLimit
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestHeader
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.http.FilePart
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.mvc.HandlerInfo
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.ServerSentEvent
import org.vaxcer.web.http.StandardHttpStatus
import org.vaxcer.web.http.HttpMethod.GET
import org.vaxcer.web.http.HttpMethod.POST
import org.vaxcer.web.routing.Router
import org.vaxcer.web.routing.routes
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.reflect.KFunction
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid

class OpenApiGeneratorTest {
    @Serializable
    enum class Status { @SerialName("active") ACTIVE, @SerialName("closed") CLOSED }

    @Serializable
    data class Page<T>(val items: List<T>, val next: String?)

    @Serializable
    @JvmInline
    value class UserId(val value: Uuid)

    @Serializable
    data class User(
        val id: UserId,
        @SerialName("display_name") val name: String,
        val status: Status,
        val createdAt: Instant,
        val manager: User? = null,
        val tags: Set<String> = emptySet(),
        @Transient val internal: String = "",
    )

    data class CreateUser(val name: String, val age: Int?)

    @Serializable
    data class Groups<T>(val byName: Map<String, List<T?>?>, val latest: T)

    @Serializable
    sealed interface Result<out T>

    @Serializable
    @SerialName("success")
    data class Success<T>(val value: T) : Result<T>

    @Serializable
    @SerialName("failure")
    data class Failure(val message: String) : Result<Nothing>

    @Serializable
    sealed interface Lookup {
        @Serializable data object Missing : Lookup
        @Serializable data class Present<T>(val value: T) : Lookup
    }

    class UserController {
        fun get(@PathVariable id: UUID, @RequestHeader("X-Tenant") tenant: String?, @CookieValue session: String): User = error("unused")

        @RateLimit(requests = 60)
        fun list(limit: Int = 20, status: List<Status>): Page<User> = error("unused")

        fun page(@Pagination(defaultSize = 8, maxSize = 50) request: PageRequest): Page<User> = error("unused")

        @ResponseStatus(status = StandardHttpStatus.CREATED)
        suspend fun create(@RequestBody body: CreateUser): User = error("unused")

        fun avatar(@PathVariable id: UUID, @FormField file: FilePart, @FormField note: String?) = Unit

        fun filter(
            @RequestParam tags: Set<String>,
            @RequestHeader ids: List<Int>,
            @RequestParam @Size(min = 1) regions: List<String>,
            @RequestParam @Size(min = 1) labels: List<String>?,
            @RequestParam @NotEmpty codes: Set<String>?,
            @RequestHeader @NotNull groups: Set<String> = emptySet(),
            @RequestBody records: List<Int>,
        ) = Unit

        fun attachments(@FormField files: List<FilePart>, @FormField title: String) = Unit

        fun stream(): Flow<User> = emptyFlow()
        fun text(): Flow<String> = emptyFlow()
        fun bytes(): Flow<ByteArray> = emptyFlow()

        fun groups(): Groups<Status?> = error("unused")

        fun result(): Result<String> = error("unused")

        fun lookup(): Lookup = error("unused")

        fun importUsers(@RequestBody users: Flow<CreateUser>): Flow<ServerSentEvent<String>> = emptyFlow()
    }

    class NumberedController {
        fun read() = Unit
        fun read_1() = Unit
    }

    private val document: Map<String, Any?> = run {
        val router = Router()
        val user = UserController()
        router.documentedRoute(UserController::class, GET, "/users/{id}", user::get)
        router.documentedRoute(UserController::class, GET, "/users", user::list)
        router.documentedRoute(UserController::class, POST, "/users", user::create)
        router.documentedRoute(UserController::class, POST, "/users/{id}/avatar", user::avatar)
        router.documentedRoute(UserController::class, GET, "/users/stream", user::stream)
        router.routes { get("/lambda/{name}") { HttpResponse.ok("") } }
        OpenApiGenerator(OpenApiInfo(title = "Users", version = "2")).generate(router.routes)
    }

    private fun at(vararg keys: String, source: Map<String, Any?> = document): Any? =
        keys.fold(source as Any?) { node, key -> (node as Map<*, *>)[key] }

    @Test
    fun `when a handler declares typed parameters then the document records their location and requirement`() {
        assertEquals(
            listOf(
                mapOf("name" to "id", "in" to "path", "required" to true, "schema" to mapOf("type" to "string", "format" to "uuid")),
                mapOf("name" to "X-Tenant", "in" to "header", "required" to false, "schema" to mapOf("type" to "string")),
                mapOf("name" to "session", "in" to "cookie", "required" to true, "schema" to mapOf("type" to "string")),
            ),
            at("paths", "/users/{id}", "get", "parameters"),
        )
        assertEquals(
            listOf(
                mapOf("name" to "limit", "in" to "query", "required" to false, "schema" to mapOf("type" to "integer", "format" to "int32")),
                mapOf("name" to "status", "in" to "query", "required" to false, "schema" to mapOf("type" to "array", "items" to mapOf("type" to "string", "enum" to listOf("ACTIVE", "CLOSED")))),
            ),
            at("paths", "/users", "get", "parameters"),
        )
    }

    @Test
    fun `when a function handles several operations then each operation ID is unique`() {
        val router = Router()
        val user = UserController()
        router.documentedRoute(UserController::class, GET, "/users", user::list)
        router.documentedRoute(UserController::class, POST, "/users", user::list)
        router.documentedRoute(UserController::class, GET, "/members", user::list)
        val generator = OpenApiGenerator()
        repeat(2) {
            val doc = generator.generate(router.routes)
            val ids = listOf("/users" to "get", "/users" to "post", "/members" to "get")
                .map { (path, method) -> at("paths", path, method, "operationId", source = doc) }
            assertEquals(listOf<Any?>("UserController.list", "UserController.list_1", "UserController.list_2"), ids)
        }
    }

    @Test
    fun `when a numbered ID is the name of another function then that function keeps its ID`() {
        val router = Router()
        val controller = NumberedController()
        router.documentedRoute(NumberedController::class, GET, "/a", controller::read)
        router.documentedRoute(NumberedController::class, POST, "/a", controller::read)
        router.documentedRoute(NumberedController::class, GET, "/b", controller::read_1)
        val doc = OpenApiGenerator().generate(router.routes)
        val ids = listOf("/a" to "get", "/a" to "post", "/b" to "get")
            .map { (path, method) -> at("paths", path, method, "operationId", source = doc) }
        assertEquals(listOf<Any?>("NumberedController.read", "NumberedController.read_2", "NumberedController.read_1"), ids)
    }

    @Test
    fun `a page request exposes two optional query parameters with configured limits`() {
        val router = Router()
        router.documentedRoute(UserController::class, GET, "/page", UserController()::page)
        val doc = OpenApiGenerator().generate(router.routes)
        assertEquals(listOf(
            mapOf("name" to "page", "in" to "query", "required" to false,
                "schema" to mapOf("type" to "integer", "format" to "int64", "minimum" to 0, "default" to 0)),
            mapOf("name" to "size", "in" to "query", "required" to false,
                "schema" to mapOf("type" to "integer", "minimum" to 1, "maximum" to 50, "default" to 8)),
        ), at("paths", "/page", "get", "parameters", source = doc))
    }

    @Test
    fun `collection inputs are optional when the binder accepts an empty collection`() {
        val router = Router()
        val controller = UserController()
        router.documentedRoute(UserController::class, POST, "/filter", controller::filter)
        router.documentedRoute(UserController::class, POST, "/attachments", controller::attachments)
        val doc = OpenApiGenerator().generate(router.routes)

        val parameters = at("paths", "/filter", "post", "parameters", source = doc) as List<*>
        val required = parameters.associate {
            val parameter = it as Map<*, *>
            (parameter["name"] as String) to (parameter["required"] as Boolean)
        }
        assertEquals(mapOf("tags" to false, "ids" to false, "regions" to true,
            "labels" to false, "codes" to true, "groups" to true), required)
        assertEquals(true, at("paths", "/filter", "post", "requestBody", "required", source = doc))
        assertEquals(listOf("title"), at("paths", "/attachments", "post", "requestBody", "content",
            "multipart/form-data", "schema", "required", source = doc))
    }

    @Test
    fun `only a rate limited method declares a retry interval`() {
        assertEquals(
            mapOf("type" to "integer", "minimum" to 1),
            at("paths", "/users", "get", "responses", "429", "headers", "Retry-After", "schema"),
        )
        assertNull(at("paths", "/users", "post", "responses", "429"))
    }

    @Test
    fun `when a schema has generic or nullable fields then the document preserves their types and JSON names`() {
        assertEquals(mapOf("type" to "string", "format" to "uuid"), at("components", "schemas", "UserId"))
        assertEquals(
            mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "id" to mapOf("\$ref" to "#/components/schemas/UserId"),
                    "display_name" to mapOf("type" to "string"),
                    "status" to mapOf("type" to "string", "enum" to listOf("active", "closed")),
                    "createdAt" to mapOf("type" to "string", "format" to "date-time"),
                    "manager" to mapOf("anyOf" to listOf(mapOf("\$ref" to "#/components/schemas/User"), mapOf("type" to "null"))),
                    "tags" to mapOf("type" to "array", "items" to mapOf("type" to "string"), "uniqueItems" to true),
                ),
                "required" to listOf("id", "display_name", "status", "createdAt"),
            ),
            at("components", "schemas", "User"),
        )
        assertEquals(
            mapOf("type" to "array", "items" to mapOf("\$ref" to "#/components/schemas/User")),
            at("components", "schemas", "PageUser", "properties", "items"),
        )
    }

    @Test
    fun `when a handler consumes or produces a body then the document describes its media type and schema`() {
        assertEquals(mapOf("\$ref" to "#/components/schemas/CreateUser"), at("paths", "/users", "post", "requestBody", "content", "application/json", "schema"))
        assertEquals(setOf("201", "400"), (at("paths", "/users", "post", "responses") as Map<*, *>).keys)
        assertEquals(
            mapOf("type" to "object", "properties" to mapOf("file" to mapOf("type" to "string", "format" to "binary"), "note" to mapOf("type" to "string")), "required" to listOf("file")),
            at("paths", "/users/{id}/avatar", "post", "requestBody", "content", "multipart/form-data", "schema"),
        )
        assertEquals(mapOf("description" to "OK"), at("paths", "/users/{id}/avatar", "post", "responses", "200"))
        assertEquals("array", at("paths", "/users/stream", "get", "responses", "200", "content", "application/json", "schema", "type"))
    }

    @Test
    fun `a sealed response binds the handler type arguments to its variants`() {
        val router = Router()
        router.documentedRoute(UserController::class, GET, "/result", UserController()::result)
        val doc = OpenApiGenerator().generate(router.routes)
        val base = at("components", "schemas", "ResultString", source = doc) as Map<*, *>
        val mapping = mapOf("success" to "#/components/schemas/SuccessString", "failure" to "#/components/schemas/Failure")
        assertEquals(mapOf("propertyName" to "type", "mapping" to mapping), base["discriminator"])
        assertEquals(mapping.values.toSet(), (base["oneOf"] as List<*>).map { (it as Map<*, *>)["\$ref"] }.toSet())
        assertEquals(mapOf("type" to "string"), at("components", "schemas", "SuccessString", "properties", "value", source = doc))
    }

    @Test
    fun `an unbound sealed subtype leaves neither partial alternatives nor unused components`() {
        val router = Router()
        router.documentedRoute(UserController::class, GET, "/lookup", UserController()::lookup)
        val doc = OpenApiGenerator().generate(router.routes)
        val schemas = at("components", "schemas", source = doc) as Map<*, *>
        assertEquals(setOf("Lookup"), schemas.keys)
        val base = schemas["Lookup"] as Map<*, *>
        assertNull(base["oneOf"])
        assertNull(base["discriminator"])
    }

    @Test
    fun `nullable generic values remain nullable inside collections and enum constraints`() {
        val router = Router()
        router.documentedRoute(UserController::class, GET, "/groups", UserController()::groups)
        val doc = OpenApiGenerator().generate(router.routes)
        val nullableStatus = mapOf("type" to listOf("string", "null"), "enum" to listOf("active", "closed", null))
        assertEquals(nullableStatus, at("components", "schemas", "GroupsStatus", "properties", "latest", source = doc))
        assertEquals(listOf("byName", "latest"), at("components", "schemas", "GroupsStatus", "required", source = doc))
        assertEquals(mapOf("type" to listOf("array", "null"), "items" to nullableStatus),
            at("components", "schemas", "GroupsStatus", "properties", "byName", "additionalProperties", source = doc))
    }

    @Test
    fun `when a lambda route has a path variable then the document includes a required path parameter`() {
        assertEquals(
            listOf(mapOf("name" to "name", "in" to "path", "required" to true, "schema" to mapOf("type" to "string"))),
            at("paths", "/lambda/{name}", "get", "parameters"),
        )
        assertEquals("3.1.0", document["openapi"])
        assertEquals(mapOf("title" to "Users", "version" to "2"), document["info"])
    }

    @Test
    fun `when a document is regenerated then excluded paths and unused schemas are absent`() {
        val router = Router()
        router.documentedRoute(UserController::class, GET, "/users/{id}", UserController()::get)
        router.routes { get("/status") { HttpResponse.ok("") } }
        val generator = OpenApiGenerator()
        val first = generator.generate(router.routes)
        assertEquals(setOf("/users/{id}", "/status"), (first["paths"] as Map<*, *>).keys)

        val next = generator.generate(router.routes, exclude = setOf("/users/{id}"))

        assertEquals(setOf("/status"), (next["paths"] as Map<*, *>).keys)
        assertNull(next["components"])
    }

    @Test
    fun `OpenAPI 3_2 places CONNECT in additionalOperations alongside standard methods`() {
        val router = Router()
        router.routes {
            route(HttpMethod.CONNECT, "/tunnel") { HttpResponse.ok("") }
            get("/tunnel") { HttpResponse.ok("") }
        }
        val info = OpenApiInfo(title = "Tunnel", version = "2")
        val result = OpenApiGenerator("3.2.1", info).generate(router.routes)
        val operation = mapOf("responses" to mapOf("default" to mapOf("description" to "Response")))

        assertEquals("3.2.1", result["openapi"])
        assertEquals("2", at("info", "version", source = result))
        assertEquals(
            mapOf("get" to operation, "additionalOperations" to mapOf("CONNECT" to operation)),
            at("paths", "/tunnel", source = result),
        )
    }

    @Test
    fun `stream schemas describe NDJSON records and server-sent events for each spec version`() {
        val router = Router()
        router.documentedRoute(UserController::class, POST, "/import", UserController()::importUsers)
        val latest = OpenApiGenerator("3.2.1").generate(router.routes)
        val initial = OpenApiGenerator("3.2.0").generate(router.routes)
        assertEquals(latest + ("openapi" to "3.2.0"), initial)
        val default = OpenApiGenerator().generate(router.routes)
        val record = mapOf("\$ref" to "#/components/schemas/CreateUser")
        fun ndjson(doc: Map<String, Any?>) = at("paths", "/import", "post", "requestBody", "content", "application/x-ndjson", source = doc)
        fun events(doc: Map<String, Any?>) = at("paths", "/import", "post", "responses", "200", "content", "text/event-stream", source = doc)

        assertEquals(mapOf("itemSchema" to record), ndjson(latest))
        val eventStream = events(latest) as Map<*, *>
        assertEquals(setOf("text/event-stream"), (at("paths", "/import", "post", "responses", "200", "content", source = latest) as Map<*, *>).keys)
        assertEquals(setOf("itemSchema"), eventStream.keys)
        assertEquals("object", (eventStream["itemSchema"] as Map<*, *>)["type"])
        assertEquals(mapOf("schema" to record), ndjson(default))
        assertEquals(mapOf("schema" to mapOf("type" to "string")), events(default))
    }

    @Test
    fun `stream responses list their default format first and the alternatives selected by Accept`() {
        val router = Router()
        val controller = UserController()
        router.documentedRoute(UserController::class, GET, "/users", controller::stream)
        router.documentedRoute(UserController::class, GET, "/text", controller::text)
        router.documentedRoute(UserController::class, GET, "/bytes", controller::bytes)
        for (version in listOf("3.1.0", "3.2.0", "3.2.1")) {
            val doc = OpenApiGenerator(version).generate(router.routes)
            fun content(path: String) = at("paths", path, "get", "responses", "200", "content", source = doc) as Map<*, *>
            for ((path, default) in mapOf("/users" to "application/json", "/text" to "text/plain", "/bytes" to "application/octet-stream")) {
                assertEquals(listOf(default, "application/json", "text/event-stream", "application/x-ndjson").distinct(), content(path).keys.toList())
            }
            fun array(items: Map<String, Any?>) = mapOf("schema" to mapOf("type" to "array", "items" to items))
            assertEquals(array(mapOf("type" to "string")), content("/text")["application/json"])
            assertEquals(array(mapOf("type" to "string", "contentEncoding" to "base64")), content("/bytes")["application/json"])
            if (version == "3.1.0") {
                assertEquals(emptyMap<String, Any?>(), content("/users")["application/x-ndjson"])
            } else {
                assertEquals(mapOf("itemSchema" to mapOf("\$ref" to "#/components/schemas/User")), content("/users")["application/x-ndjson"])
                assertEquals(mapOf("itemSchema" to mapOf("type" to "array", "items" to mapOf("type" to "integer", "format" to "int32"))), content("/bytes")["application/x-ndjson"])
                assertEquals("object", at("paths", "/users", "get", "responses", "200", "content", "text/event-stream", "itemSchema", "type", source = doc))
            }
        }
    }

    @Test
    fun `an unsupported specification version is rejected`() {
        assertFailsWith<IllegalArgumentException> { OpenApiGenerator("4.0.0") }
    }
}

internal fun Router.documentedRoute(controller: KClass<*>, method: HttpMethod, path: String, target: KFunction<*>) {
    val info = mockk<HandlerInfo> {
        every { function } returns target
        every { controllerType } returns controller
    }
    add(method, path, mockk { every { handlerInfo } returns info })
}
