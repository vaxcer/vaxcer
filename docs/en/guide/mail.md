---
description: Configure SMTP and send plain text or HTML email from a vaxcer application
---

# Send email

To send email, inject the `MailSender` that `vaxcer` provides and call its suspend function `send`. You can also send email from [workers and one-off tasks](./application-modes).

For the default SMTP sender, add Angus Mail to the app’s `build.gradle.kts`. Angus Mail brings in the Jakarta Mail API. If you register your own `MailSender` as a Vaxel, it replaces the default sender and you can omit Angus Mail.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    runtimeOnly("org.eclipse.angus:angus-mail:2.0.5")
}
```

## Configure SMTP {#configure}

Set the SMTP hostname in `application.toml` to register the default `MailSender`. The example reads the password directly from `SMTP_PASSWORD` without expanding placeholders in its value. Omit both credentials if your SMTP relay accepts unauthenticated connections.

```toml
[vaxcer.mail]
host = "smtp.example.com"
username = "mailer@example.com"
tls-mode = "STARTTLS"

[vaxcer.env]
"vaxcer.mail.password" = { name = "SMTP_PASSWORD", literal = true }
```

| Key under `vaxcer.mail` | Default | Description |
| --- | --- | --- |
| `host` | None | SMTP hostname. Set it to enable the sender. |
| `port` | `587` with `STARTTLS`, `465` with `IMPLICIT_TLS` | SMTP port. Set it if your server uses a different port. |
| `username`, `password` | None | SMTP credentials. Set both to authenticate. |
| `tls-mode` | `STARTTLS` | `STARTTLS` requires the server to upgrade the connection to TLS before authentication. `IMPLICIT_TLS` starts with TLS. Both modes verify the SMTP hostname against the server certificate. |
| `connect-timeout` | `"5s"` | Time limit for opening the SMTP socket. |
| `read-timeout` | `"30s"` | Time limit for each socket read or write. |

The app opens an SMTP connection when it sends a message. Template rendering and SMTP I/O run on the [blocking worker pool](./execution-model). A successful call means the SMTP server accepted the message for delivery. The sender reports provider failures during preparation or submission as `MailSendException`. If closing the connection fails after acceptance, the sender logs a warning and returns successfully.

## Compose a message {#message}

Use `MailBody.Text` for literal content in `plainText` or `html`. Supply both to let a mail client choose which format to display. Give each recipient a separate entry in `to`, `cc`, or `bcc`.

For a template, register a [TemplateEngine Vaxel](./templates) and use `MailBody.Template` in either body. The engine receives the template name and model at send time. For an inline image, put the image in `inlineImages` and reference its content ID in the HTML. In this example, the `welcome` template contains `<img src="cid:logo@example.com" alt="Company logo">`. Pass attachment and image contents as byte arrays.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.mail.MailAttachment
import org.vaxcer.mail.MailBody
import org.vaxcer.mail.MailInlineImage
import org.vaxcer.mail.MailMessage
import org.vaxcer.mail.MailSender

@Component
class WelcomeEmails(private val mailSender: MailSender) {
    suspend fun send(to: List<String>, name: String, guide: ByteArray, logo: ByteArray) {
        mailSender.send(
            MailMessage(
                from = "mailer@example.com",
                to = to,
                subject = "Welcome",
                plainText = MailBody.Text("Welcome, $name!"),
                html = MailBody.Template("welcome", mapOf("name" to name)),
                attachments = listOf(MailAttachment("guide.pdf", "application/pdf", guide)),
                inlineImages = listOf(MailInlineImage("logo@example.com", "image/png", logo)),
            ),
        )
    }
}
```

## Check sent messages in a test {#testing}

Use `RecordingMailSender` from [`vaxcer-test`](./testing). Pass it directly to the code under test or register it with `replace(MailSender::class, RecordingMailSender())` in a test Vaxel configuration. Assert against `sentMessages`. The recorder stores the messages as submitted, including any template names and models. Call `clear()` to reset a recorder that tests share.
