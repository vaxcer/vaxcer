@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package org.vaxcer.web.mvc

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import kotlinx.serialization.Transient
import kotlinx.serialization.SerialName
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.annotation.ExceptionHandler
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.Produces
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpMethod
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.HttpResponse
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.MediaType
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.Router
import org.vaxcer.web.template.TemplateEngine
import org.vaxcer.web.template.View
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlinx.serialization.cbor.Cbor
import java.nio.file.Path
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProducesTest {
    @Serializable
    data class User(val name: String, val id: Int, val email: String? = null)

    private val kim = User("김", 1)
    private val builtins = BuiltinBodyFormats()

    private fun handlers(controller: Any, vararg writers: MessageBodyWriter, engine: TemplateEngine? = null): Map<String, suspend (Map<String, String>) -> HttpResponse> =
        ControllerRegistrar(Router(), KotlinxJsonCodec(), customBodyWriters = writers.toList(), templateEngine = engine)
            .register(controller).associate { route ->
                route.pattern.raw to { sent: Map<String, String> ->
                    route.handler.handle(mockk {
                        every { headers } returns HttpHeaders.of(*sent.toList().toTypedArray())
                        every { method } returns HttpMethod.GET
                    })
                }
            }

    private val HttpResponse.type get() = headers["Content-Type"]
    private val HttpResponse.text get() = body.decodeToString()

    inner class Formats {
        @GetMapping("/csv") @Produces(MediaType.TEXT_CSV) fun csv() = listOf(kim, User("Lee, \"J\"", 2, "j@example.com"))
        @GetMapping("/csv-empty") @Produces(MediaType.TEXT_CSV) suspend fun noRows(): ResponseEntity<List<User>> = ResponseEntity.ok(emptyList())
        @GetMapping("/cbor") @Produces(MediaType.APPLICATION_CBOR) fun cbor() = kim
        @GetMapping("/plain") @Produces(MediaType.TEXT_PLAIN) fun plain() = 42
        @GetMapping("/html") @Produces(MediaType.TEXT_HTML) fun html() = "<h1>안녕</h1>"
        @GetMapping("/js") @Produces(MediaType.TEXT_JAVASCRIPT) fun js() = "alert(1)"
        @GetMapping("/png") @Produces(MediaType.IMAGE_PNG) fun png() = byteArrayOf(1, 2)
        @GetMapping("/json") @Produces("application/vnd.user+json") fun json() = kim
        @GetMapping("/ndjson") @Produces(MediaType.APPLICATION_NDJSON) fun ndjson(): Flow<User> = flowOf(kim, kim)
        @GetMapping("/unannotated") fun unannotated() = kim
    }

    @Test
    fun `an annotated handler encodes its value in the declared format`() = runTest {
        val routes = handlers(Formats())
        val json = """{"name":"김","id":1,"email":null}"""
        val expected = mapOf(
            "/csv" to ("text/csv; charset=UTF-8" to "name,id,email\n김,1,\n\"Lee, \"\"J\"\"\",2,j@example.com\n"),
            "/csv-empty" to ("text/csv; charset=UTF-8" to "name,id,email\n"),
            "/plain" to ("text/plain; charset=UTF-8" to "42"),
            "/html" to ("text/html; charset=UTF-8" to "<h1>안녕</h1>"),
            "/js" to ("text/javascript; charset=UTF-8" to "alert(1)"),
            "/json" to ("application/vnd.user+json" to json),
            "/unannotated" to ("application/json" to json),
        )
        for ((path, response) in expected) {
            val actual = routes.getValue(path)(mapOf("Accept" to "application/xml"))
            assertEquals(response, actual.type to actual.text, path)
            assertNull(actual.headers["Vary"], path)
        }
        assertContentEquals(byteArrayOf(1, 2), routes.getValue("/png")(emptyMap()).body)
        assertEquals(kim, Cbor.decodeFromByteArray(User.serializer(), routes.getValue("/cbor")(emptyMap()).body))
        val stream = routes.getValue("/ndjson")(emptyMap())
        assertEquals("application/x-ndjson", stream.type)
        assertEquals("$json\n$json\n", stream.stream!!.toList().joinToString("") { it.decodeToString() })
    }

    @Serializable
    private class Blob(val data: ByteArray)

    @Test
    fun `built-in writers reject incomplete generic declarations with a format error`() {
        val type = typeOf<List<Map<String, *>>>()
        for (format in listOf(MediaType.APPLICATION_CBOR, MediaType.TEXT_CSV)) {
            val error = assertFailsWith<IllegalStateException> {
                ReturnValueWriter(KotlinxJsonCodec(), HttpStatus.OK, type, listOf(format), builtins.writers)
            }
            assertContains(error.message.orEmpty(), "cannot write $type as $format")
        }
    }

    @Test
    fun `negotiation offers only writable formats for a generic body known at runtime`() = runTest {
        val formats = listOf(MediaType.APPLICATION_CBOR, MediaType.TEXT_CSV, MediaType.APPLICATION_JSON)
        val request = mockk<HttpRequest> { every { headers } returns HttpHeaders.of("Accept" to "application/cbor, text/csv") }
        val writer = ReturnValueWriter(KotlinxJsonCodec(), HttpStatus.OK, typeOf<ResponseEntity<*>>(), formats, builtins.writers)
        val list = writer.write(ResponseEntity.ok(listOf(kim)), request)
        assertEquals("application/json", list.type)
        assertEquals("Accept", list.headers["Vary"])
        assertEquals("application/cbor", writer.write(ResponseEntity.ok(kim), request).type)
    }

    @Test
    fun `CBOR reads and writes byte array properties as byte strings`() {
        val mediaType = MediaType.APPLICATION_CBOR
        val writer = builtins.writers.single { mediaType in it.mediaTypes }
        val reader = builtins.readers.single { mediaType in it.mediaTypes }
        val blob = Blob(byteArrayOf(0, -1))
        val bytes = "bf64646174614200ffff".hexToByteArray() // {_ "data": h'00ff'}
        assertContentEquals(bytes, writer.write(blob, typeOf<Blob>(), mediaType))
        assertContentEquals(blob.data, (reader.read(bytes, typeOf<Blob>(), mediaType) as Blob).data)
    }

    private interface Event

    @Serializable
    private data class Envelope(@Contextual val value: Any) : Event

    @Test
    fun `CBOR uses contextual and polymorphic serializers from the application`() {
        val json = Json {
            serializersModule = SerializersModule {
                contextual(Any::class) { Long.serializer() }
                polymorphic(Event::class) { subclass(Envelope::class) }
            }
        }
        val formats = BuiltinBodyFormats(json)
        val mediaType = MediaType.APPLICATION_CBOR
        val writer = formats.writers.single { mediaType in it.mediaTypes }
        val reader = formats.readers.single { mediaType in it.mediaTypes }
        for ((type, value) in listOf(typeOf<Any>() to 42L, typeOf<Event>() to Envelope(42L))) {
            assertTrue(writer.supports(type))
            assertTrue(reader.supports(type))
            assertEquals(value, reader.read(writer.write(value, type, mediaType), type, mediaType))
        }
    }

    @Produces(MediaType.APPLICATION_JSON, MediaType.APPLICATION_XML, MediaType.TEXT_CSV)
    inner class Negotiated {
        @GetMapping("/users") fun users() = listOf(kim)
        @GetMapping("/override") @Produces(MediaType.APPLICATION_YAML) fun override() = kim
        @GetMapping("/header") fun header() = ResponseEntity.ok(kim).header("Content-Type", "application/cbor")
        @GetMapping("/failure") fun failure(): User = error("broken")
        @ExceptionHandler fun handle(error: IllegalStateException) = mapOf("message" to error.message)
    }

    @Test
    fun `Accept selects one of several declared formats`() = runTest {
        val users = handlers(Negotiated(), FixedWriter(listOf("application/xml", "application/yaml"))).getValue("/users")
        val cases = mapOf(
            "*/*" to "application/json",
            "text/csv" to "text/csv; charset=UTF-8",
            "application/*;q=0.5, text/*" to "text/csv; charset=UTF-8",
            "application/json;q=0.1, */*;q=0.5" to "application/xml",
            "text/html, application/xml;q=0.9, */*;q=0.8" to "application/xml",
            "application/xml, application/json" to "application/xml",
            "application/json;q=0, image/png" to "application/json",
            "application/xml;q=2, text/csv;q=0.1" to "text/csv; charset=UTF-8",
        )
        for ((accept, expected) in cases) {
            val response = users(mapOf("Accept" to accept))
            assertEquals(expected, response.type, accept)
            assertEquals("Accept", response.headers["Vary"])
        }
        assertEquals("application/json", users(emptyMap()).type)
    }

    @Test
    fun `the closest format declaration applies and errors keep their own format`() = runTest {
        val routes = handlers(Negotiated(), FixedWriter(listOf("application/xml", "application/yaml")))
        val accept = mapOf("Accept" to "application/xml")
        assertEquals("application/yaml", routes.getValue("/override")(accept).type)
        assertEquals("application/cbor", routes.getValue("/header")(accept).type)
        assertEquals("application/json", routes.getValue("/failure")(accept).type)
    }

    class UnknownFormat { @GetMapping("/a") @Produces("application/unknown") fun get() = mapOf("a" to 1) }
    class ObjectAsText { @GetMapping("/a") @Produces("text/plain") fun get() = User("a", 1) }
    class ScalarAsCsv { @GetMapping("/a") @Produces("text/csv") fun get() = listOf(1) }
    @Serializable
    data class Node(val name: String, val parent: Node?)
    @Serializable
    data class Order(val id: Int, val items: List<User>)
    @Serializable
    data class Labels(val id: Int, val values: Map<String, String>)
    class ListOfObjectsAsCsv { @GetMapping("/a") @Produces("text/csv") fun get() = Order(1, emptyList()) }
    class MapAsCsv { @GetMapping("/a") @Produces("text/csv") fun get() = Labels(1, emptyMap()) }
    class RecursiveTypeAsCsv { @GetMapping("/a") @Produces("text/csv") fun get() = Node("a", null) }
    class StreamAsXml { @GetMapping("/a") @Produces("application/xml") fun get(): Flow<User> = flowOf() }
    class Wildcard { @GetMapping("/a") @Produces("text/*") fun get() = "a" }

    @Test
    fun `registration rejects a format that the return type does not support`() {
        val controllers = listOf(
            UnknownFormat(), ObjectAsText(), ScalarAsCsv(), ListOfObjectsAsCsv(), MapAsCsv(), RecursiveTypeAsCsv(), StreamAsXml(), Wildcard(),
        )
        for (controller in controllers) {
            val error = assertFailsWith<IllegalStateException>(controller::class.simpleName) { handlers(controller) }
            assertContains(error.message.orEmpty(), "${controller::class.simpleName}.get()")
        }
    }

    class RuntimeFormat {
        @GetMapping("/xml") fun xml() = ResponseEntity.ok(User("a", 1)).header("Content-Type", "application/xml")
        @GetMapping("/unknown") fun unknown() = ResponseEntity.ok(User("a", 1)).header("Content-Type", "application/unknown")
        @GetMapping("/any") fun any(): ResponseEntity<*> = ResponseEntity.ok(User("a", 1)).header("Content-Type", "text/csv")
    }

    @Test
    fun `a Content-Type header selects the encoding or fails instead of sending mislabeled JSON`() = runTest {
        val routes = handlers(RuntimeFormat(), FixedWriter(listOf("application/xml")))
        assertEquals("custom", routes.getValue("/xml")(emptyMap()).text)
        assertEquals("name,id,email\na,1,\n", routes.getValue("/any")(emptyMap()).text)
        assertFailsWith<IllegalStateException> { routes.getValue("/unknown")(emptyMap()) }
    }

    @Serializable
    data class Address(val city: String, @SerialName("zip_code") val zip: String?)
    @Serializable
    data class Contact(val name: String, val address: Address?, val tags: List<String>, val scores: List<Int?>, val balance: Int, @Transient val secret: String = "x")

    class Contacts {
        @GetMapping("/contacts") @Produces(MediaType.TEXT_CSV)
        fun contacts() = listOf(
            Contact("=1+1", Address("Seoul", null), listOf("@a", "b"), listOf(1, null), -5),
            Contact("Kim", null, emptyList(), emptyList(), 0),
        )
        @GetMapping("/none") @Produces(MediaType.TEXT_CSV) fun none(): List<Contact> = emptyList()
    }

    @Test
    fun `a CSV row flattens nested objects and joins plain lists`() = runTest {
        val header = "name,address.city,address.zip_code,tags,scores,balance\n"
        val routes = handlers(Contacts())
        assertEquals("$header=1+1,Seoul,,@a;b,1;,-5\nKim,,,,,0\n", routes.getValue("/contacts")(emptyMap()).text.replace("\"", ""))
        assertEquals(header, routes.getValue("/none")(emptyMap()).text)
    }

    @Test
    fun `formula escaping changes text cells but not numbers`() = runTest {
        val response = handlers(Contacts(), CsvBodyWriter(escapeFormulas = true)).getValue("/contacts")(emptyMap())
        assertEquals("'=1+1,Seoul,,'@a;b,1;,-5", response.text.lines()[1].replace("\"", ""))
    }

    private class FixedWriter(override val mediaTypes: List<String>) : MessageBodyWriter {
        override fun write(value: Any, type: KType, contentType: String) = "custom".toByteArray()
    }

    @Test
    fun `a registered writer replaces a built-in format but not JSON`() = runTest {
        assertEquals("custom", handlers(Formats(), FixedWriter(listOf("text/csv"))).getValue("/csv")(emptyMap()).text)
        assertFailsWith<IllegalStateException> { handlers(Formats(), FixedWriter(listOf("application/json"))) }
    }

    class Pages {
        @GetMapping("/page") fun page() = View("users", "name" to "김")
        @GetMapping("/status") fun status() = ResponseEntity.status(HttpStatus.NOT_FOUND, View("missing"))
        @GetMapping("/feed") @Produces(MediaType.APPLICATION_XML) fun feed() = View("feed")
        @GetMapping("/error") fun fail(): View = error("broken")
        @ExceptionHandler fun handle(error: IllegalStateException) = View("error", "message" to error.message)
    }

    @Test
    fun `a view is rendered by the registered template engine`() = runTest {
        val engine = TemplateEngine { template, model -> "$template $model" }
        val routes = handlers(Pages(), engine = engine)
        val page = routes.getValue("/page")(emptyMap())
        assertEquals("text/html; charset=UTF-8" to "users {name=김}", page.type to page.text)
        val status = routes.getValue("/status")(emptyMap())
        assertEquals(404 to "missing {}", status.status.code to status.text)
        assertEquals("application/xml", routes.getValue("/feed")(emptyMap()).type)
        assertEquals("error {message=broken}", routes.getValue("/error")(emptyMap()).text)
        val missing = assertFailsWith<IllegalStateException> { handlers(Pages()) }
        assertContains(missing.message.orEmpty(), "TemplateEngine")
    }

    class Files(private val directory: Path) {
        @GetMapping("/report") fun report(): Path = directory.resolve("report.csv")
        @GetMapping("/download") fun download() = ResponseEntity.ok(directory.resolve("report.csv").toFile()).attachment("보고서 \"1\".csv")
        @GetMapping("/typed") @Produces("application/vnd.report") fun typed() = directory.resolve("report.csv")
        @GetMapping("/missing") fun missing(): Path = directory.resolve("missing.csv")
        @GetMapping("/directory") fun directory(): Path = directory
    }

    @Test
    fun `a file response supports download names, ranges, and conditional requests`(@TempDir directory: Path) = runTest {
        java.nio.file.Files.writeString(directory.resolve("report.csv"), "0123456789")
        val routes = handlers(Files(directory))
        val report = routes.getValue("/report")
        val whole = report(emptyMap())
        assertEquals(listOf("text/csv; charset=UTF-8", "0123456789", "bytes"), listOf(whole.type, whole.text, whole.headers["Accept-Ranges"]))
        val part = report(mapOf("Range" to "bytes=2-4"))
        assertEquals(listOf(206, "234", "bytes 2-4/10"), listOf(part.status.code, part.text, part.headers["Content-Range"]))
        assertEquals(304, report(mapOf("If-None-Match" to whole.headers["ETag"]!!)).status.code)
        assertEquals("application/vnd.report", routes.getValue("/typed")(emptyMap()).type)
        assertEquals(
            "attachment; filename=\"___ _1_.csv\"; filename*=UTF-8''%EB%B3%B4%EA%B3%A0%EC%84%9C%20%221%22.csv",
            routes.getValue("/download")(emptyMap()).headers["Content-Disposition"],
        )
        for (path in listOf("/missing", "/directory")) {
            assertEquals(404, assertFailsWith<ResponseStatusException> { routes.getValue(path)(emptyMap()) }.status.code)
        }
    }
}
