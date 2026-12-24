package org.vaxcer.netty

import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpVersion
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AltSvcHandlerTest {
    @Test
    fun `only final responses without an application policy advertise the UDP port`() {
        val channel = EmbeddedChannel(AltSvcHandler(8443))
        try {
            val interim = DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE)
            val error = DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.NOT_FOUND)
            val custom = DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
            custom.headers().set("Alt-Svc", "clear")
            channel.writeOutbound(interim, error, custom)

            assertNull(channel.readOutbound<HttpResponse>().headers().get(HttpHeaderNames.ALT_SVC))
            assertEquals("h3=\":8443\"", channel.readOutbound<HttpResponse>().headers().get(HttpHeaderNames.ALT_SVC))
            assertEquals(listOf("clear"), channel.readOutbound<HttpResponse>().headers().getAll(HttpHeaderNames.ALT_SVC))
        } finally {
            channel.finishAndReleaseAll()
        }
    }
}
