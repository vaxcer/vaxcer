package org.vaxcer.mail

import org.vaxcer.runtime.blocking
import org.vaxcer.web.template.TemplateEngine
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.MimeMessage
import org.slf4j.LoggerFactory
import java.util.Properties
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal enum class MailTlsMode { STARTTLS, IMPLICIT_TLS }

internal class MailProperties(
    /** SMTP server hostname. When absent, the framework does not register a default mail sender. */
    val host: String,
    /** SMTP server port. Defaults to 587 with STARTTLS and 465 with implicit TLS. */
    val port: Int? = null,
    /** Account name. Set both username and password to use SMTP authentication. */
    val username: String? = null,
    /** Account password. */
    val password: String? = null,
    /** STARTTLS upgrades the connection before authentication. IMPLICIT_TLS uses TLS from the start. */
    val tlsMode: MailTlsMode = MailTlsMode.STARTTLS,
    /** Maximum time to open a connection. */
    val connectTimeout: Duration = 5.seconds,
    /** Maximum time for a socket read or write. */
    val readTimeout: Duration = 30.seconds,
) {
    val smtpPort: Int get() = port ?: if (tlsMode == MailTlsMode.STARTTLS) 587 else 465

    init {
        require(host.isNotBlank()) { "vaxcer.mail.host must not be blank" }
        require(port == null || port in 1..65535) { "vaxcer.mail.port must be between 1 and 65535" }
        require((username == null && password == null) || (!username.isNullOrBlank() && !password.isNullOrEmpty())) {
            "Set both vaxcer.mail.username and vaxcer.mail.password for SMTP authentication"
        }
        requireSocketTimeout(connectTimeout, "connect-timeout")
        requireSocketTimeout(readTimeout, "read-timeout")
    }

    fun smtpProperties(): Properties = Properties().apply {
        val startTls = tlsMode == MailTlsMode.STARTTLS
        setProperty("mail.smtp.auth", (username != null).toString())
        setProperty("mail.smtp.starttls.enable", startTls.toString())
        setProperty("mail.smtp.starttls.required", startTls.toString())
        setProperty("mail.smtp.ssl.enable", (!startTls).toString())
        setProperty("mail.smtp.ssl.checkserveridentity", "true")
        setProperty("mail.smtp.connectiontimeout", connectTimeout.inWholeMilliseconds.toString())
        setProperty("mail.smtp.timeout", readTimeout.inWholeMilliseconds.toString())
        setProperty("mail.smtp.writetimeout", readTimeout.inWholeMilliseconds.toString())
    }

    private fun requireSocketTimeout(value: Duration, key: String) {
        require(value in 1.milliseconds..Int.MAX_VALUE.milliseconds) {
            "vaxcer.mail.$key must be between 1 and ${Int.MAX_VALUE} milliseconds"
        }
    }
}

internal class SmtpMailSender(
    private val properties: MailProperties,
    private val templateEngine: TemplateEngine?,
) : MailSender {
    private val session = Session.getInstance(properties.smtpProperties())

    override suspend fun send(message: MailMessage): Unit = blocking {
        try {
            val mimeMessage = message.toMimeMessage(session, templateEngine)
            submit(session.getTransport("smtp"), mimeMessage)
        } catch (failure: MessagingException) {
            throw MailSendException(failure)
        }
    }

    internal fun submit(transport: Transport, message: MimeMessage) {
        var accepted = false
        try {
            transport.use {
                it.connect(properties.host, properties.smtpPort, properties.username, properties.password)
                it.sendMessage(message, message.allRecipients)
                accepted = true
            }
        } catch (failure: Exception) {
            if (!accepted) throw failure
            log.warn("Could not close the SMTP connection after the server accepted the message", failure)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(SmtpMailSender::class.java)
    }
}
