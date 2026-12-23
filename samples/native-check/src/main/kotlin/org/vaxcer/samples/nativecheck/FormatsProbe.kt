package org.vaxcer.samples.nativecheck

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import org.vaxcer.core.Component
import org.vaxcer.web.annotation.Consumes
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.Produces
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.http.MediaType
import org.vaxcer.web.http.ResponseEntity
import org.vaxcer.web.template.TemplateEngine
import org.vaxcer.web.template.View
import java.nio.file.Files
import java.nio.file.Path

@Serializable
data class Address(val city: String, val zip: String?)

@Serializable
data class Contact(val name: String, val address: Address?, val tags: List<String>, val since: String)

/** Exercises each built-in format with a nested object, a nullable field, and a list. */
@Controller
@RequestMapping("/formats")
class FormatsController {
    private val contact = Contact("Kim", Address("Seoul", null), listOf("a", "b"), "2026-01-02")
    private val file = Files.writeString(Files.createTempFile("formats-", ".pdf"), "0123456789")

    @GetMapping("/contact")
    @Produces(MediaType.APPLICATION_JSON, MediaType.TEXT_CSV, MediaType.APPLICATION_CBOR)
    fun contact(): Contact = contact

    @PostMapping("/contact")
    @Consumes(MediaType.APPLICATION_JSON, MediaType.APPLICATION_CBOR)
    fun echo(@RequestBody contact: Contact): Contact = contact

    @GetMapping("/file")
    fun file(): ResponseEntity<Path> = ResponseEntity.ok(file).attachment("report.pdf")

    @GetMapping("/zip")
    fun zip(): ResponseEntity<Flow<ByteArray>> = ResponseEntity.zip("files.zip") {
        entry("memo.txt", "hello")
        entry("report.pdf", file)
    }

    @GetMapping("/view")
    fun view(): View = View("page", "name" to "Kim")
}

@Component
class ProbeTemplateEngine : TemplateEngine {
    override fun render(template: String, model: Map<String, Any?>): String = "<h1>$template ${model["name"]}</h1>"
}
