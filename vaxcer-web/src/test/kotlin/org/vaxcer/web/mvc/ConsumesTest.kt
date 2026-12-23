@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package org.vaxcer.web.mvc

import kotlinx.serialization.Serializable
import io.mockk.every
import io.mockk.mockk
import org.vaxcer.web.annotation.Consumes
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.error.BindingException
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.HttpHeaders
import org.vaxcer.web.http.HttpRequest
import org.vaxcer.web.http.MediaType
import org.vaxcer.web.json.KotlinxJsonCodec
import org.vaxcer.web.routing.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlinx.serialization.cbor.Cbor
import kotlin.reflect.KType
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ConsumesTest {
    @Serializable
    data class Address(val city: String, val zip: String?)
    @Serializable
    data class Contact(val name: String, val address: Address?, val tags: List<String> = emptyList(), val balance: Int = 0)

    private val kim = Contact("김", Address("Seoul", null), listOf("a", "b"), -5)
    private var received: Any? = null

    private suspend fun post(controller: Any, path: String, contentType: String?, body: ByteArray, vararg readers: MessageBodyReader): Any? {
        received = null
        val routes = ControllerRegistrar(Router(), KotlinxJsonCodec(), customBodyReaders = readers.toList()).register(controller)
        routes.single { it.pattern.raw == path }.handler.handle(mockk<HttpRequest> {
            every { headers } returns HttpHeaders().apply { contentType?.let { set("Content-Type", it) } }
            every { this@mockk.body } returns body
            every { bodyAsText() } returns body.decodeToString()
        })
        return received
    }

    @Consumes(MediaType.APPLICATION_JSON, MediaType.APPLICATION_CBOR)
    inner class Contacts {
        @PostMapping("/one") fun one(@RequestBody contact: Contact) { received = contact }
        @PostMapping("/many") fun many(@RequestBody contacts: List<Contact>) { received = contacts }
        @PostMapping("/text") fun text(@RequestBody text: String) { received = text }
        @PostMapping("/vendor") @Consumes("application/vnd.contact+json") fun vendor(@RequestBody contact: Contact) { received = contact }
    }

    inner class JsonOnly {
        @PostMapping("/one") fun one(@RequestBody contact: Contact) { received = contact }
    }

    private val body = KotlinxJsonCodec().write(kim)

    @Test
    fun `the Content-Type selects the reader for a listed format`() = runTest {
        assertEquals(kim, post(Contacts(), "/one", "APPLICATION/JSON; charset=UTF-8", body))
        assertEquals(kim, post(Contacts(), "/one", "application/cbor", Cbor.encodeToByteArray(Contact.serializer(), kim)))
        assertEquals(kim, post(Contacts(), "/one", null, body))
        assertEquals(kim, post(Contacts(), "/vendor", "application/vnd.contact+json", body))
        assertEquals(listOf(kim), post(Contacts(), "/many", "application/json", KotlinxJsonCodec().write(listOf(kim))))
    }

    @Test
    fun `a Content-Type that is not listed returns 415`() = runTest {
        val cases = listOf(
            Triple(Contacts(), "/one", "text/csv"),
            Triple(Contacts(), "/text", "text/plain"),
            Triple(Contacts(), "/vendor", "application/json"),
            Triple(JsonOnly(), "/one", "application/xml"),
        )
        for ((controller, path, type) in cases) {
            val error = assertFailsWith<ResponseStatusException>("$path $type") { post(controller, path, type, body) }
            assertEquals(415, error.status.code)
        }
    }

    @Test
    fun `malformed input returns 400 and names the property`() = runTest {
        assertFailsWith<BindingException> { post(Contacts(), "/one", "application/cbor", byteArrayOf(0x7f)) }
        val invalid = """{"name":"a","address":null,"balance":"many"}"""
        val error = assertFailsWith<BindingException> { post(Contacts(), "/one", "application/json", invalid.encodeToByteArray()) }
        assertContains(error.message.orEmpty(), "'balance'")
    }

    class UnknownFormat { @PostMapping("/a") @Consumes("application/unknown") fun read(@RequestBody body: Contact) = Unit }
    class CsvBody { @PostMapping("/a") @Consumes("text/csv") fun read(@RequestBody body: List<Contact>) = Unit }
    class StreamFromXml { @PostMapping("/a") @Consumes("application/xml") fun read(@RequestBody body: Flow<Contact>) = Unit }
    class Wildcard { @PostMapping("/a") @Consumes("*/*") fun read(@RequestBody body: String) = Unit }

    @Test
    fun `registration rejects a format that the parameter type cannot be read from`() = runTest {
        for (controller in listOf(UnknownFormat(), CsvBody(), StreamFromXml(), Wildcard())) {
            val error = assertFailsWith<IllegalStateException>(controller::class.simpleName) { post(controller, "/a", null, ByteArray(0)) }
            assertContains(error.message.orEmpty(), "${controller::class.simpleName}.read()")
        }
    }

    @Test
    fun `a registered reader replaces a built-in format but not JSON`() = runTest {
        class FixedReader(override val mediaTypes: List<String>) : MessageBodyReader {
            override fun read(bytes: ByteArray, type: KType, contentType: String) = Contact("custom", null)
        }
        assertEquals(Contact("custom", null), post(Contacts(), "/one", "application/cbor", body, FixedReader(listOf("application/cbor"))))
        assertFailsWith<IllegalStateException> { post(Contacts(), "/one", null, body, FixedReader(listOf("application/json"))) }
    }
}
