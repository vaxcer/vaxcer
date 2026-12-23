---
description: vaxcer 앱에서 SMTP를 설정하고 일반 텍스트와 HTML 이메일 보내기
---

# 이메일 보내기

이메일을 보내려면 `vaxcer`가 제공하는 `MailSender`를 주입받고 `suspend` 함수인 `send`를 호출하세요. [워커 모드와 일회성 작업](./application-modes)에서도 이메일을 보낼 수 있습니다.

기본 SMTP 발송기를 사용하려면 앱의 `build.gradle.kts`에 Angus Mail을 추가하세요. Angus Mail은 Jakarta Mail API를 함께 가져옵니다. 직접 구현한 `MailSender`를 Vaxel로 등록하면 기본 발송기를 사용하지 않으므로 Angus Mail을 생략할 수 있습니다.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    runtimeOnly("org.eclipse.angus:angus-mail:2.0.5")
}
```

## SMTP 설정하기 {#configure}

`application.toml`에 SMTP 호스트 이름을 지정하면 기본 `MailSender`가 등록됩니다. 아래 예제는 `SMTP_PASSWORD` 환경 변수에서 비밀번호를 읽습니다. 비밀번호에 플레이스홀더가 있어도 그대로 사용합니다. SMTP 릴레이에서 인증이 필요 없다면 사용자 이름과 비밀번호를 모두 생략하세요.

```toml
[vaxcer.mail]
host = "smtp.example.com"
username = "mailer@example.com"
tls-mode = "STARTTLS"

[vaxcer.env]
"vaxcer.mail.password" = { name = "SMTP_PASSWORD", literal = true }
```

| `vaxcer.mail` 하위 키 | 기본값 | 설명 |
| --- | --- | --- |
| `host` | 없음 | SMTP 호스트 이름. 기본 발송기를 활성화하려면 지정하세요. |
| `port` | `STARTTLS`는 `587`, `IMPLICIT_TLS`는 `465` | SMTP 포트. 서버가 다른 포트를 사용하면 지정하세요. |
| `username`, `password` | 없음 | SMTP 인증 정보. 인증하려면 둘 다 지정하세요. |
| `tls-mode` | `STARTTLS` | `STARTTLS`는 인증 전에 연결을 TLS로 전환합니다. `IMPLICIT_TLS`는 처음부터 TLS로 연결합니다. 두 모드 모두 서버 인증서의 호스트 이름을 확인합니다. |
| `connect-timeout` | `"5s"` | SMTP 소켓 연결에 걸리는 시간의 상한. |
| `read-timeout` | `"30s"` | 소켓 읽기나 쓰기 한 번에 걸리는 시간의 상한. |

앱은 이메일을 보낼 때 SMTP에 연결합니다. 템플릿 렌더링과 SMTP 입출력은 [블로킹 워커 풀](./execution-model)에서 실행합니다. `send`가 성공하면 SMTP 서버가 이메일을 받아 배달을 시도합니다. 메일 준비나 전송 중 메일 라이브러리가 실패를 보고하면 `MailSendException`이 발생합니다. 서버가 메일을 접수한 뒤 연결을 닫다가 오류가 발생하면 경고만 기록합니다.

## 이메일 작성하기 {#message}

본문을 직접 작성하려면 `plainText`나 `html`에 `MailBody.Text`를 넣으세요. 두 본문을 모두 넣으면 메일 클라이언트가 표시할 형식을 선택합니다. 수신자 주소는 `to`, `cc`, `bcc` 목록에 한 개씩 넣으세요.

템플릿을 사용하려면 [TemplateEngine Vaxel](./templates)을 등록하고 본문에 `MailBody.Template`을 넣으세요. 메일을 보낼 때 엔진에 템플릿 이름과 모델을 전달합니다. 본문에 이미지를 넣으려면 `inlineImages`에 이미지를 담고 HTML에서 콘텐츠 ID를 참조하세요. 아래 예제의 `welcome` 템플릿에는 `<img src="cid:logo@example.com" alt="Company logo">`가 들어 있습니다. 첨부 파일과 이미지 데이터는 바이트 배열로 전달하세요.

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

## 테스트에서 보낸 이메일 확인하기 {#testing}

[`vaxcer-test`](./testing)의 `RecordingMailSender`를 사용하세요. 테스트 대상에 직접 전달하거나 테스트 Vaxel 설정에서 `replace(MailSender::class, RecordingMailSender())`로 등록하세요. `sentMessages`에서 메시지를 확인할 수 있습니다. 기록에는 발송 요청에 넣은 템플릿 이름과 모델도 포함됩니다. 여러 테스트에서 기록기를 공유한다면 `clear()`로 기록을 비우세요.
