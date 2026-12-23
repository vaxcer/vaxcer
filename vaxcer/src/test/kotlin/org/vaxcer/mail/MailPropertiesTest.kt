package org.vaxcer.mail

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class MailPropertiesTest {
    @Test
    fun `STARTTLS requires an upgrade and uses bounded socket timeouts`() {
        val settings = MailProperties(host = "smtp.example.com")
        val properties = settings.smtpProperties()

        assertEquals(587, settings.smtpPort)
        assertEquals("true", properties.getProperty("mail.smtp.starttls.enable"))
        assertEquals("true", properties.getProperty("mail.smtp.starttls.required"))
        assertEquals("false", properties.getProperty("mail.smtp.ssl.enable"))
        assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"))
        assertEquals("false", properties.getProperty("mail.smtp.auth"))
        assertEquals("5000", properties.getProperty("mail.smtp.connectiontimeout"))
        assertEquals("30000", properties.getProperty("mail.smtp.timeout"))
        assertEquals("30000", properties.getProperty("mail.smtp.writetimeout"))
    }

    @Test
    fun `implicit TLS starts encrypted and retains the configured port and timeouts`() {
        val settings = MailProperties(
            host = "smtp.example.com",
            port = 2465,
            username = "mailer",
            password = "example",
            tlsMode = MailTlsMode.IMPLICIT_TLS,
            connectTimeout = 1500.milliseconds,
            readTimeout = 2500.milliseconds,
        )
        val properties = settings.smtpProperties()

        assertEquals(465, MailProperties("smtp.example.com", tlsMode = MailTlsMode.IMPLICIT_TLS).smtpPort)
        assertEquals(2465, settings.smtpPort)
        assertEquals("false", properties.getProperty("mail.smtp.starttls.enable"))
        assertEquals("false", properties.getProperty("mail.smtp.starttls.required"))
        assertEquals("true", properties.getProperty("mail.smtp.ssl.enable"))
        assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"))
        assertEquals("true", properties.getProperty("mail.smtp.auth"))
        assertEquals("1500", properties.getProperty("mail.smtp.connectiontimeout"))
        assertEquals("2500", properties.getProperty("mail.smtp.timeout"))
        assertEquals("2500", properties.getProperty("mail.smtp.writetimeout"))
        assertFalse(properties.containsValue("example"))
    }

    @Test
    fun `rejects incomplete credentials and invalid socket settings`() {
        assertFailsWith<IllegalArgumentException> { MailProperties("smtp.example.com", username = "mailer") }
        assertFailsWith<IllegalArgumentException> { MailProperties("smtp.example.com", port = 0) }
        assertFailsWith<IllegalArgumentException> { MailProperties("smtp.example.com", connectTimeout = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { MailProperties("smtp.example.com", readTimeout = Duration.INFINITE) }
    }
}
