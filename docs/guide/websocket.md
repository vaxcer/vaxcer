---
description: WebSocket 경로 등록, 메시지 송수신, 연결 종료, 크기 제한, 압축
---

# WebSocket

`routes` 블록의 `webSocket`으로 경로를 등록하세요. 다음 예제는 받은 텍스트를 그대로 돌려보냅니다.

```kotlin
runVaxcer<App> {
    routes {
        webSocket("/echo") { session ->
            for (message in session.incoming) {
                if (message is WebSocketMessage.Text) session.send(message.text)
            }
        }
    }
}
```

`webSocket`은 GET 경로를 등록합니다. 업그레이드 요청이 아닌 GET 요청에는 `Upgrade: websocket` 헤더와 함께 426으로 응답합니다. 컨트롤러에서는 `HttpResponse.webSocket { session -> ... }`을 반환하세요.

업그레이드 요청도 일반 요청처럼 필터와 [접근 정책](./security)을 거칩니다. 핸들러가 실행되는 시점에는 핸드셰이크가 끝난 상태입니다. 인증이나 출처 검사는 핸드셰이크 전에 필터나 접근 정책에서 처리하세요. 브라우저는 교차 출처 WebSocket 요청에 CORS를 적용하지 않으므로, 쿠키로 인증한다면 업그레이드 요청을 처리하는 필터에서 `request.headers["Origin"]`이 허용한 출처인지 확인하세요.

## 메시지 주고받기

| API | 동작 |
|---|---|
| `session.incoming` | 받은 메시지 채널. `WebSocketMessage.Text`나 `WebSocketMessage.Binary`가 들어옵니다. 클라이언트가 연결을 닫으면 마지막 메시지까지 전달한 뒤 채널도 닫힙니다. |
| `session.send(text)`, `session.send(bytes)` | 텍스트나 바이너리 메시지를 보냅니다. 연결이 닫혔으면 `IOException`이 발생합니다. |
| `session.close(code, reason)` | 닫기 프레임을 보내고 연결을 닫습니다. |
| `session.request` | 업그레이드 요청. 경로 변수, 헤더, 쿠키를 읽을 수 있습니다. |

조각난 프레임은 하나의 메시지로 합쳐서 전달합니다. 핑에는 서버가 자동으로 퐁을 보냅니다. 핸들러가 메시지를 읽지 않으면 서버는 소켓 읽기를 멈추므로 메모리에 메시지가 계속 쌓이지 않습니다.

## 연결 종료

| 상황 | 닫기 코드 |
|---|---|
| 핸들러가 정상적으로 반환 | `1000` |
| 서버가 [정상 종료](./server#정상-종료)를 시작함, 또는 핸들러가 취소됨 | `1001` |
| [블로킹 워커 큐](./execution-model#워커-대기열-제한)가 가득 차거나 대기 시간이 지나 핸들러의 작업이 거절됨 | `1013` |
| 핸들러가 그 밖의 예외로 실패함 | `1011` |
| 메시지가 크기 제한을 넘음 | `1009` |
| 잘못된 프레임 | `1002` |

클라이언트가 먼저 닫으면 서버는 바로 응답하고 연결을 닫습니다. 핸들러는 닫기 프레임보다 먼저 도착한 메시지를 계속 읽을 수 있습니다. 5초가 지나도 끝나지 않으면 서버가 핸들러를 취소합니다. 이 시간에 `session.send`를 호출하면 `IOException`이 발생합니다. 메시지마다 답장하는 핸들러는 보내기 전에 `session.isOpen`을 확인해야 나머지 메시지도 처리할 수 있습니다.

서버가 먼저 닫거나 닫기 프레임 없이 연결이 끊기면, 연결이 끝나는 즉시 핸들러를 취소하고 읽지 않은 메시지를 버립니다.

연결에 `vaxcer.server.idle-timeout` 동안 수신이 없으면 서버가 핑을 보냅니다. 다음 한 주기 동안에도 응답이 없으면 연결을 닫습니다.

## 크기 제한

```toml
[vaxcer.server.websocket]
max-frame-size = "64KB"
max-message-size = "1MB"
```

`max-frame-size`는 프레임 하나, `max-message-size`는 조각을 합친 메시지 하나의 최대 크기입니다. 넘으면 `1009`로 연결을 닫습니다.

## 압축

```toml
[vaxcer.server.websocket]
compression = true
```

켜면 클라이언트가 `Sec-WebSocket-Extensions: permessage-deflate`를 제안할 때 이 확장(RFC 7692)을 수락합니다. 브라우저는 기본으로 이 확장을 제안합니다. 핸들러 코드는 바뀌지 않습니다. 서버가 메시지를 압축하고 풀어서 전달합니다.

- 압축을 푼 메시지에도 `max-message-size`를 적용합니다. 작은 압축 프레임이 큰 메시지로 풀리면 연결을 닫습니다.
- 압축은 연결마다 CPU와 메모리를 더 씁니다. JSON처럼 반복이 많은 텍스트 메시지에서 효과가 큽니다. 이미 압축된 바이너리에는 켜지 마세요.

## 제한 사항

- WebSocket은 HTTP/1.1 연결에서만 동작합니다. HTTP/2 연결의 요청은 업그레이드하지 않습니다(RFC 8441 미지원). HTTP/2를 켠 서버에서도 클라이언트가 HTTP/1.1로 연결하면 동작합니다.
