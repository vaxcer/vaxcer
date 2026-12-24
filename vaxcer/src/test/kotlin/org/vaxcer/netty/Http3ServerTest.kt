package org.vaxcer.netty

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

class Http3ServerTest {
    @Test
    fun `only zero disables the QUIC idle timeout`() {
        assertEquals(0L, quicIdleTimeoutMillis(Duration.ZERO))
        assertEquals(1L, quicIdleTimeoutMillis(500.microseconds))
        assertEquals(60_000L, quicIdleTimeoutMillis(60.seconds))
    }
}
