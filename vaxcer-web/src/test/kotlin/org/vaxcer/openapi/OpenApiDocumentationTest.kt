package org.vaxcer.openapi

import org.vaxcer.web.annotation.Consumes
import org.vaxcer.web.annotation.Produces
import org.vaxcer.web.annotation.RateLimit
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.http.HttpMethod.GET
import org.vaxcer.web.http.HttpMethod.HEAD
import org.vaxcer.web.http.HttpMethod.POST
import org.vaxcer.web.http.HttpMethod.PUT
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.routing.Router
import org.vaxcer.web.template.View
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SETTINGS_REF = "#/components/schemas/AccountSettings"
private const val PROBLEM_REF = "#/components/schemas/SettingsProblem"

class OpenApiDocumentationTest {
    @Schema(description = "A product")
    data class Product(
        @param:Schema(description = "Stock keeping unit", example = "SKU-1") val sku: String,
        @param:Schema(example = "3") val stock: Int,
    )
    data class Problem(val message: String)

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @JsonClassDiscriminator("kind")
    sealed interface Result {
        val id: String
    }

    @Serializable
    @SerialName("ready")
    data class Success(@SerialName("result_id") override val id: String) : Result

    @Serializable
    @SerialName("failed")
    data class Failure(@SerialName("result_id") override val id: String) : Result

    data class Search(
        @field:Size(min = 1, max = 3) val terms: List<String>,
        @field:Pattern(regexp = "[A-Z]+") val region: String?,
    )

    class ProductController {
        @ApiOperation(summary = "List products", description = "Sorted by SKU.", tags = ["catalog"])
        fun list(@RequestParam @Schema(description = "Page size", example = "20") limit: Int): List<Product> = error("unused")

        @ApiResponse(status = 409, description = "Duplicate SKU", type = Problem::class,
            headers = [ApiHeader("Retry-After", Int::class, "Delay in seconds")],
            content = [ApiContent("application/problem+json", Problem::class,
                examples = [ApiExample("duplicate", """{"message":"Duplicate SKU"}""", summary = "Duplicate item")]),
                ApiContent("application/pdf", ByteArray::class)])
        @ApiResponse(status = 200, description = "Created or updated")
        @Deprecated("Use PUT")
        fun create(@RequestBody product: Product): Product = error("unused")

        fun search(@RequestParam @Min(1) @Max(100) limit: Int, @RequestBody body: Search): Result = error("unused")
    }

    class ResponseController {
        @ApiResponse(status = 200, content = [
            ApiContent("application/json", examples = [ApiExample("stock", """{"stock":invalid,"stock":3}""")]),
        ])
        fun invalidExample(): Product = error("unused")

        @ApiResponse(status = 200, description = "Product list", headers = [ApiHeader("ETag")], inferReturnType = true)
        fun list(): List<Product> = error("unused")

        @ResponseStatus(201)
        @Produces("application/vnd.example+json")
        @ApiResponse(status = 201, inferReturnType = true)
        @ApiResponse(status = 202, inferReturnType = true)
        fun create(): ResponseEntity<Product> = error("unused")

        @ResponseStatus(404)
        @ApiResponse(status = 404, inferReturnType = true)
        fun missing(): Problem = error("unused")

        @ApiResponse(status = 200, inferReturnType = true)
        fun empty() = Unit

        @ApiResponse(status = 200, type = Problem::class, inferReturnType = true)
        fun typed(): Product = error("unused")

        @ApiResponse(status = 200, ref = PROBLEM_REF, inferReturnType = true)
        fun referenced(): Product = error("unused")

        @ApiResponse(status = 200, content = [ApiContent("text/plain", String::class)], inferReturnType = true)
        fun text(): Product = error("unused")

        @ResponseStatus(204)
        @ApiResponse(status = 204, headers = [ApiHeader("ETag")], inferReturnType = true)
        fun replace(): ResponseEntity<Product> = error("unused")

        @ResponseStatus(205)
        fun reset(): List<Product> = error("unused")

        @ResponseStatus(304)
        @ApiResponse(status = 304, description = "Not changed", type = Problem::class, headers = [ApiHeader("ETag")])
        @ApiResponse(status = 204, ref = PROBLEM_REF)
        @ApiResponse(status = 205, content = [ApiContent("text/plain", String::class)])
        fun unchanged(): Product = error("unused")

        @RateLimit(requests = 60)
        @ApiResponse(status = 200, description = "Found", type = Product::class, headers = [ApiHeader("ETag")])
        @ApiResponse(status = 404, description = "Missing", content = [ApiContent("text/plain", String::class)])
        fun limited(): Product = error("unused")
    }

    class SettingsController {
        data class AccountSettings(val internalId: Int)
        data class SettingsProblem(val internalMessage: String)

        @ApiOperation(requestBodyRef = SETTINGS_REF)
        @ApiResponse(status = 200, type = String::class, ref = SETTINGS_REF)
        @ApiResponse(status = 409, type = SettingsProblem::class, content = [
            ApiContent("application/json", type = Int::class, ref = PROBLEM_REF, examples = [ApiExample("empty", "{}")]),
        ])
        fun update(@RequestBody @Schema(description = "Updates") body: Map<String, Any?>): AccountSettings = error("unused")

        @ApiOperation(requestBodyRef = SETTINGS_REF)
        fun noBody() = Unit

        @ApiOperation(requestBodyRef = SETTINGS_REF)
        fun text(@RequestBody body: String) = Unit

        @ApiOperation(requestBodyRef = SETTINGS_REF)
        fun binary(@RequestBody body: ByteArray) = Unit

        @ApiOperation(requestBodyRef = SETTINGS_REF)
        fun stream(@RequestBody body: Flow<Problem>) = Unit
    }

    @Suppress("DEPRECATION") // The fixture documents a deprecated operation.
    private fun document(info: OpenApiInfo): Map<String, Any?> {
        val router = Router()
        val products = ProductController()
        router.documentedRoute(ProductController::class, GET, "/products", products::list)
        router.documentedRoute(ProductController::class, POST, "/products", products::create)
        return OpenApiGenerator(info).generate(router.routes)
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.at(vararg keys: String): Any? = keys.fold(this as Any?) { node, key -> (node as Map<String, Any?>)[key] }

    @Test
    fun `when a controller supplies documentation annotations then operations and schemas include descriptions and examples`() {
        val document = document(OpenApiInfo())
        assertEquals("List products", document.at("paths", "/products", "get", "summary"))
        assertEquals("Sorted by SKU.", document.at("paths", "/products", "get", "description"))
        assertEquals(listOf("catalog"), document.at("paths", "/products", "get", "tags"))
        assertEquals(
            mapOf("name" to "limit", "in" to "query", "description" to "Page size", "required" to true,
                "schema" to mapOf("type" to "integer", "format" to "int32"), "example" to 20.toBigInteger()),
            (document.at("paths", "/products", "get", "parameters") as List<*>).single(),
        )
        assertEquals("A product", document.at("components", "schemas", "Product", "description"))
        assertEquals(
            mapOf("type" to "string", "description" to "Stock keeping unit", "examples" to listOf("SKU-1")),
            document.at("components", "schemas", "Product", "properties", "sku"),
        )
        assertEquals(listOf(3.toBigInteger()), document.at("components", "schemas", "Product", "properties", "stock", "examples"))
    }

    @Test
    fun `when a handler declares extra responses or deprecation then the operation records them`() {
        val document = document(OpenApiInfo())
        assertEquals(true, document.at("paths", "/products", "post", "deprecated"))
        assertEquals("Created or updated", document.at("paths", "/products", "post", "responses", "200", "description"))
        assertNull(document.at("paths", "/products", "post", "responses", "200", "content"))
        assertEquals(
            mapOf("\$ref" to "#/components/schemas/Problem"),
            document.at("paths", "/products", "post", "responses", "409", "content", "application/json", "schema"),
        )
        assertEquals(listOf("200", "400", "409"), (document.at("paths", "/products", "post", "responses") as Map<*, *>).keys.toList())
    }

    @Test
    fun `when return type inference is enabled then the description and headers accompany the array schema`() {
        val router = Router()
        router.documentedRoute(ResponseController::class, GET, "/products", ResponseController()::list)
        for (version in listOf("3.1.0", "3.2.1")) {
            val document = OpenApiGenerator(version).generate(router.routes)
            val response = document.at("paths", "/products", "get", "responses", "200") as Map<*, *>
            assertEquals("Product list", response["description"])
            assertEquals(mapOf("ETag" to mapOf("schema" to mapOf("type" to "string"))), response["headers"])
            val array = mapOf("type" to "array", "items" to mapOf("\$ref" to "#/components/schemas/Product"))
            assertEquals(mapOf("application/json" to mapOf("schema" to array)), response["content"])
            assertEquals("A product", document.at("components", "schemas", "Product", "description"))
        }
    }

    @Test
    fun `only the handler's own success status can infer a body and its declared media type`() {
        val router = Router()
        val controller = ResponseController()
        router.documentedRoute(ResponseController::class, POST, "/products", controller::create)
        router.documentedRoute(ResponseController::class, GET, "/missing", controller::missing)
        router.documentedRoute(ResponseController::class, GET, "/empty", controller::empty)
        val document = OpenApiGenerator().generate(router.routes)
        val schema = mapOf("\$ref" to "#/components/schemas/Product")
        assertEquals(
            mapOf("application/vnd.example+json" to mapOf("schema" to schema)),
            document.at("paths", "/products", "post", "responses", "201", "content"),
        )
        assertNull(document.at("paths", "/products", "post", "responses", "202", "content"))
        assertNull(document.at("paths", "/missing", "get", "responses", "404", "content"))
        assertNull(document.at("paths", "/empty", "get", "responses", "200", "content"))
    }

    @Test
    fun `explicit response bodies take precedence without registering the return type`() {
        val router = Router()
        val controller = ResponseController()
        router.documentedRoute(ResponseController::class, GET, "/typed", controller::typed)
        router.documentedRoute(ResponseController::class, GET, "/referenced", controller::referenced)
        router.documentedRoute(ResponseController::class, GET, "/text", controller::text)
        val document = OpenApiGenerator().generate(router.routes)
        fun content(path: String) = document.at("paths", path, "get", "responses", "200", "content")

        assertEquals(mapOf("application/json" to mapOf("schema" to mapOf("\$ref" to "#/components/schemas/Problem"))), content("/typed"))
        assertEquals(mapOf("application/json" to mapOf("schema" to mapOf("\$ref" to PROBLEM_REF))), content("/referenced"))
        assertEquals(mapOf("text/plain" to mapOf("schema" to mapOf("type" to "string"))), content("/text"))
        assertNull(document.at("components", "schemas", "Product"))
    }

    @Test
    fun `statuses without content omit an explicit body but keep the description and headers`() {
        val router = Router()
        router.documentedRoute(ResponseController::class, GET, "/products", ResponseController()::unchanged)
        val document = OpenApiGenerator().generate(router.routes)
        val etag = mapOf("ETag" to mapOf("schema" to mapOf("type" to "string")))
        assertEquals(
            mapOf(
                "204" to mapOf("description" to "No Content"),
                "205" to mapOf("description" to "Reset Content"),
                "304" to mapOf("description" to "Not changed", "headers" to etag),
            ),
            document.at("paths", "/products", "get", "responses"),
        )
        assertNull(document["components"])
    }

    @Test
    fun `HEAD operations and 204 or 205 responses keep the description and headers without a body`() {
        val router = Router()
        val controller = ResponseController()
        router.documentedRoute(ResponseController::class, HEAD, "/products", controller::list)
        router.documentedRoute(ResponseController::class, PUT, "/products", controller::replace)
        router.documentedRoute(ResponseController::class, POST, "/products", controller::reset)
        val document = OpenApiGenerator().generate(router.routes)
        fun response(method: String, status: String) = document.at("paths", "/products", method, "responses", status) as Map<*, *>
        val etag = mapOf("ETag" to mapOf("schema" to mapOf("type" to "string")))

        assertEquals(mapOf("description" to "Product list", "headers" to etag), response("head", "200"))
        assertEquals(mapOf("description" to "No Content", "headers" to etag), response("put", "204"))
        assertEquals(mapOf("description" to "Reset Content"), response("post", "205"))
        assertNull(document["components"])
    }

    @Test
    fun `when a route handles GET and HEAD then only GET documents the explicit and rate limit bodies`() {
        val router = Router()
        val controller = ResponseController()
        for (method in listOf(GET, HEAD)) router.documentedRoute(ResponseController::class, method, "/products", controller::limited)
        val document = OpenApiGenerator().generate(router.routes)
        fun responses(method: String) = document.at("paths", "/products", method, "responses") as Map<*, *>

        val get = responses("get")
        assertEquals(setOf("200", "404", "429"), get.keys)
        assertTrue(get.values.all { "content" in it as Map<*, *> })
        assertEquals(get.mapValues { (_, response) -> response as Map<*, *> - "content" }, responses("head"))
        assertNotNull(document.at("paths", "/products", "head", "responses", "429", "headers", "Retry-After"))
    }

    @Test
    fun `each documented media type can supply a model and named JSON examples alongside response headers`() {
        val response = document(OpenApiInfo()).at("paths", "/products", "post", "responses", "409") as Map<*, *>
        assertEquals(mapOf("Retry-After" to mapOf("description" to "Delay in seconds",
            "schema" to mapOf("type" to "integer", "format" to "int32"))), response["headers"])
        val content = response["content"] as Map<*, *>
        assertEquals(setOf("application/json", "application/problem+json", "application/pdf"), content.keys)
        assertEquals(mapOf("schema" to mapOf("type" to "string", "format" to "binary")), content["application/pdf"])
        assertEquals(mapOf(
            "schema" to mapOf("\$ref" to "#/components/schemas/Problem"),
            "examples" to mapOf("duplicate" to mapOf("value" to mapOf("message" to "Duplicate SKU"), "summary" to "Duplicate item")),
        ), content["application/problem+json"])
    }

    @Test
    fun `an invalid example value cannot be hidden by a later key`() {
        val router = Router()
        router.documentedRoute(ResponseController::class, GET, "/stock", ResponseController()::invalidExample)
        val error = assertFailsWith<IllegalArgumentException> { OpenApiGenerator().generate(router.routes) }
        assertContains(error.message.orEmpty(), "Invalid JSON in OpenAPI example 'stock' for response 200 (application/json)")
    }

    @Test
    fun `request and response media can reference schemas supplied by a document customizer`() {
        val router = Router()
        router.documentedRoute(SettingsController::class, POST, "/settings", SettingsController()::update)
        val schema = mapOf("type" to "object", "additionalProperties" to false)
        val definitions = OpenApiDocumentCustomizer { doc ->
            doc.schema("AccountSettings", schema)
            doc.schema("SettingsProblem", schema)
        }

        for (version in listOf("3.1.0", "3.2.1")) {
            val doc = OpenApiGenerator(version).generate(router.routes, listOf(definitions))
            val settings = mapOf("\$ref" to SETTINGS_REF)
            assertEquals(schema, doc.at("components", "schemas", "AccountSettings"))
            assertEquals(schema, doc.at("components", "schemas", "SettingsProblem"))
            val request = mapOf(
                "required" to true,
                "description" to "Updates",
                "content" to mapOf("application/json" to mapOf("schema" to settings)),
            )
            assertEquals(request, doc.at("paths", "/settings", "post", "requestBody"))
            assertEquals(settings, doc.at("paths", "/settings", "post", "responses", "200", "content", "application/json", "schema"))
            val problem = mapOf(
                "schema" to mapOf("\$ref" to PROBLEM_REF),
                "examples" to mapOf("empty" to mapOf("value" to emptyMap<String, Any?>())),
            )
            assertEquals(problem, doc.at("paths", "/settings", "post", "responses", "409", "content", "application/json"))
        }
    }

    @Test
    fun `a request schema reference requires a JSON request body`() {
        val controller = SettingsController()
        for (handler in listOf(controller::noBody, controller::text, controller::binary, controller::stream)) {
            val router = Router()
            router.documentedRoute(SettingsController::class, POST, "/settings", handler)
            val error = assertFailsWith<IllegalArgumentException> { OpenApiGenerator().generate(router.routes) }
            assertContains(error.message.orEmpty(), "requires a JSON @RequestBody parameter")
        }
    }

    @Test
    fun `default group validation constraints describe parameters and DTO fields`() {
        val router = Router()
        router.documentedRoute(ProductController::class, POST, "/search", ProductController()::search)
        val doc = OpenApiGenerator().generate(router.routes)
        val limit = (doc.at("paths", "/search", "post", "parameters") as List<*>).single() as Map<*, *>
        assertEquals(mapOf("type" to "integer", "format" to "int32", "minimum" to 1L, "maximum" to 100L), limit["schema"])
        assertEquals(1, doc.at("components", "schemas", "Search", "properties", "terms", "minItems"))
        assertEquals(3, doc.at("components", "schemas", "Search", "properties", "terms", "maxItems"))
        assertEquals("^(?:[A-Z]+)(?![\\s\\S])", doc.at("components", "schemas", "Search", "properties", "region", "pattern"))
    }

    @Test
    fun `discriminator branches distinguish otherwise identical sealed variants by their serial names`() {
        val generator = OpenApiGenerator()
        val router = Router()
        router.documentedRoute(ProductController::class, POST, "/search", ProductController()::search)
        val doc = generator.generate(router.routes)
        val base = doc.at("components", "schemas", "Result") as Map<*, *>
        assertNull(base["required"])
        assertEquals(emptyMap<String, Any>(), base["properties"])
        assertEquals(mapOf("propertyName" to "kind", "mapping" to mapOf(
            "ready" to "#/components/schemas/Success", "failed" to "#/components/schemas/Failure")),
            base["discriminator"])
        val alternatives = base["oneOf"] as List<*>
        for (variant in listOf(Success("1"), Failure("2"))) {
            val json = Json.encodeToJsonElement(Result.serializer(), variant)
            val id = json.jsonObject.getValue("kind").jsonPrimitive.content
            val name = requireNotNull(variant::class.simpleName)
            val ref = "#/components/schemas/$name"
            assertEquals((json.jsonObject.keys - "kind").toList(), doc.at("components", "schemas", name, "required"))
            val schema = alternatives.map { it as Map<*, *> }.single { it["\$ref"] == ref }
            assertEquals(listOf("kind"), schema["required"])
            assertEquals(mapOf("kind" to mapOf("enum" to listOf(id))), schema["properties"])
        }
    }

    @Test
    fun `when bearer auth is enabled then only public routes waive the security requirement`() {
        val document = document(OpenApiInfo(bearerAuth = true, publicRoutes = setOf("GET /products")))
        assertEquals(listOf(mapOf("bearerAuth" to emptyList<String>())), document["security"])
        assertEquals(
            mapOf("type" to "http", "scheme" to "bearer", "bearerFormat" to "JWT"),
            document.at("components", "securitySchemes", "bearerAuth"),
        )
        assertEquals(emptyList<Any>(), document.at("paths", "/products", "get", "security"))
        assertNull(document.at("paths", "/products", "get", "responses", "401"))
        assertNull(document.at("paths", "/products", "post", "security"))
        assertEquals("Missing or invalid bearer token", document.at("paths", "/products", "post", "responses", "401", "description"))
    }

    @Produces("application/json", "application/xml")
    class ExportController {
        fun products(): ResponseEntity<List<Product>> = error("unused")
        @Produces("text/html") fun page(): String = error("unused")
        @Produces("application/x-ndjson") fun stream(): Flow<Product> = error("unused")
        fun delete() = Unit
        @Produces("application/pdf") fun file(): Path = error("unused")
        fun view(): View = error("unused")
        @Consumes("application/json", "application/yaml") fun save(@RequestBody product: Product) = Unit
        @Produces("image/png") fun image(): HttpResponse = error("unused")
    }

    @Test
    fun `when a handler declares its formats then the response lists each media type with the body schema`() {
        val router = Router()
        val controller = ExportController()
        val handlers = mapOf(
            "/products" to controller::products, "/page" to controller::page, "/stream" to controller::stream,
            "/delete" to controller::delete, "/file" to controller::file, "/image" to controller::image,
            "/view" to controller::view, "/save" to controller::save,
        )
        for ((path, handler) in handlers) router.documentedRoute(ExportController::class, GET, path, handler)
        val document = OpenApiGenerator(OpenApiInfo()).generate(router.routes)
        fun content(path: String) = document.at("paths", path, "get", "responses", "200", "content")

        val products = mapOf("schema" to mapOf("type" to "array", "items" to mapOf("\$ref" to "#/components/schemas/Product")))
        assertEquals(mapOf("application/json" to products, "application/xml" to products), content("/products"))
        assertEquals(mapOf("text/html" to mapOf("schema" to mapOf("type" to "string"))), content("/page"))
        assertEquals(setOf("application/json", "application/xml"), (content("/view") as Map<*, *>).keys)
        val product = mapOf("schema" to mapOf("\$ref" to "#/components/schemas/Product"))
        assertEquals(
            mapOf("application/json" to product, "application/yaml" to product),
            document.at("paths", "/save", "get", "requestBody", "content"),
        )
        assertEquals(setOf("application/x-ndjson"), (content("/stream") as Map<*, *>).keys)
        assertNull(content("/delete"))
        assertEquals(mapOf("application/pdf" to mapOf("schema" to mapOf("type" to "string", "format" to "binary"))), content("/file"))
        assertEquals(mapOf("image/png" to emptyMap<String, Any?>()), content("/image"))
    }
}
