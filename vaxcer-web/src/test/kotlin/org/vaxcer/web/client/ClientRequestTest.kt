package org.vaxcer.web.client

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ClientRequestTest {
    @Test
    fun `text uses the declared charset and defaults to UTF-8`() {
        WebClient.create().use { client ->
            val type = "text/plain; profile=\"a;b\"; Charset=\"ISO-8859-1\""
            val request = client.post("/").textBody("é", type)
            assertEquals(type, request.headerValue("Content-Type"))
            assertContentEquals(byteArrayOf(0xE9.toByte()), request.body)
            assertContentEquals("é".encodeToByteArray(), client.post("/").textBody("é", "text/plain").body)
        }
    }

    @Test
    fun `text rejects an unsupported charset before sending the request`() {
        WebClient.create().use { client ->
            assertFailsWith<IllegalArgumentException> {
                client.post("/").textBody("text", "text/plain; charset=no-such-charset")
            }
        }
    }
}
