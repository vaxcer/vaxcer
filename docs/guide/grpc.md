---
description: grpc-kotlin 서비스를 실행하고 호출마다 제한 시간을 적용하는 코루틴 스텁을 주입하는 방법
---

# gRPC

`vaxcer-grpc`를 추가하면 HTTP와 함께 gRPC를 실행할 수 있습니다. gRPC 전용 포트를 열거나 HTTP/2 포트를 공유할 수 있습니다. gRPC 서버를 시작하지 않고 클라이언트만 등록할 수도 있습니다.

## 로컬 서비스 호출하기 {#example}

`build.gradle.kts`에 의존성을 추가하세요.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-grpc:1.5.0")
}
```

다음 예제는 아래 계약으로 [Java와 Kotlin gRPC 코드를 생성한 상태](https://grpc.io/docs/languages/kotlin/basics/)에서 실행합니다. `vaxcer-grpc`는 실행에 필요한 라이브러리를 제공합니다. 앱을 빌드할 때 코드를 생성하거나 생성된 코드가 있는 모듈을 추가하세요.

```proto
syntax = "proto3";
package demo;
option java_multiple_files = true;

message Message { string text = 1; }

service Echo {
  rpc Say(Message) returns (Message);
  rpc Watch(Message) returns (stream Message);
}
```

`profile.toml`에 서버 주소와 `echo` 클라이언트를 설정하세요. 이 예제는 같은 컴퓨터에서 암호화 없이 통신합니다.

```toml
[vaxcer.grpc]
enabled = true
port = 9090

[vaxcer.grpc.client.echo]
target = "127.0.0.1:9090"
plaintext = true
deadline = "3s"
```

구현 클래스에 `@Service`를 붙여 Vaxel로 등록하세요. 서버는 `BindableService`를 구현한 Vaxel을 모두 서비스로 등록합니다. `grpcClient`에 설정과 같은 이름을 지정해 생성된 클라이언트를 등록하세요.

```kotlin
package demo

import demo.EchoGrpcKt.EchoCoroutineStub
import org.vaxcer.core.Service
import org.vaxcer.grpc.grpcClient
import org.vaxcer.runVaxcer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking

class App

@Service
class EchoService : EchoGrpcKt.EchoCoroutineImplBase() {
    override suspend fun say(request: Message): Message = request

    override fun watch(request: Message): Flow<Message> = flow {
        repeat(2) { emit(request) }
    }
}

fun main() {
    val app = runVaxcer<App> {
        vaxels { grpcClient("echo", ::EchoCoroutineStub) }
    }
    val echo = app.container.get<EchoCoroutineStub>()
    val request = Message.newBuilder().setText("hello").build()
    runBlocking {
        println(echo.say(request).text)
        echo.watch(request).collect { println(it.text) }
    }
    app.awaitTermination()
}
```

`main`을 실행하면 단일 호출이 `hello`를 한 번 출력하고 스트림이 두 번 더 출력합니다. 생성자에 `EchoCoroutineStub`을 주입해도 됩니다. 클라이언트만 사용하려면 서버 설정과 서비스 구현을 생략하세요.

응답이 하나면 `suspend` 함수를 사용하세요. 요청이나 응답을 스트리밍하려면 해당 타입을 `Flow<Message>`로 지정하세요. 양방향 스트리밍은 요청과 응답에 모두 `Flow`를 사용합니다. 클라이언트 코루틴을 취소하거나 수집을 중단하면 RPC와 서버 코루틴도 취소됩니다. 자원은 `finally`에서 정리하세요.

제한 시간은 호출할 때마다 새로 계산하며 스트림 전체에 적용됩니다. 스텁에서 더 짧은 시간을 지정하면 그 값을 사용합니다. 앱을 종료하면 컨테이너가 채널을 닫습니다.

## HTTP/2 포트 공유하기 {#shared-port}

`profile.toml`에서 서버 설정을 다음과 같이 바꾸세요. 클라이언트의 `target`도 `127.0.0.1:8080`과 같은 HTTP 서버 주소로 바꾸세요.

```toml
[vaxcer.server.http2]
enabled = true

[vaxcer.grpc]
enabled = true
share-port = true
```

서버는 HTTP 본문을 버퍼에 담기 전에 스트림별로 gRPC 요청을 구분합니다. 다른 스트림은 기존 HTTP 처리 경로를 따릅니다. 포트를 공유하면 [HTTP 서버의 TLS 설정](./server)과 동시 요청 수 제한을 적용합니다. TLS를 사용하면 클라이언트의 `plaintext = true`를 삭제하세요. 전용 포트의 인증서 설정은 [설정 레퍼런스](../reference/configuration#grpc)를 참고하세요.

## 호출 인증하기 {#authentication}

[JWT 인증](./security)을 켜면 상태 검사를 포함해 RPC마다 접근 규칙을 지정하세요. 메서드는 `POST`로, 경로는 `/패키지.서비스/메서드`와 정확히 일치하게 설정합니다. 다음 규칙은 `Say`를 호출할 때 유효한 Bearer 토큰을 요구합니다.

```toml
[[vaxcer.security.routes]]
method = "POST"
path = "/demo.Echo/Say"
access = "AUTHENTICATED"
```

토큰은 `authorization` 메타데이터에 넣어 보내세요. 서비스에서 `currentPrincipalOrNull()`로 인증 정보를 읽을 수 있습니다. 토큰이 없거나 유효하지 않으면 `UNAUTHENTICATED`를 반환합니다. 인증에 성공해도 일치하는 규칙이 없거나 권한이 부족하면 `PERMISSION_DENIED`를 반환합니다. RPC에는 HTTP 필터가 적용되지 않습니다. 호출을 가로채려면 gRPC의 `ServerInterceptor`와 `ClientInterceptor`를 Vaxel로 등록하세요.

## 서비스 상태 확인하기 {#operations}

- 앱을 시작하는 동안 서버와 각 서비스는 `NOT_SERVING`을 보고합니다. 모든 워커가 시작되면 `SERVING`을 보고합니다.
- `grpc.health.v1.Health/Check`나 `Watch`에 빈 서비스 이름을 보내면 서버 상태를, `demo.Echo`를 보내면 예제 서비스 상태를 확인할 수 있습니다. HTTP [상태 검사](./health)에도 `grpc`가 표시됩니다.
- [메트릭](./metrics)을 켜면 `vaxcer_grpc_call_duration_seconds`에 `side`, `method`, `status`별로 호출 시간을 기록합니다. 클라이언트와 서버에서 호출당 한 번씩 기록합니다.
- [추적](./tracing)을 켜면 gRPC 메타데이터로 추적 컨텍스트를 전달합니다. 코루틴이 재개돼도 컨텍스트를 유지합니다. 앱의 OpenTelemetry 전파기를 사용하며 기본값은 W3C Trace Context입니다.
- 종료를 시작하면 서버가 `NOT_SERVING`을 보고하고 새 호출을 받지 않습니다. 진행 중인 호출에는 HTTP 서버와 같은 종료 유예 시간을 적용합니다. 유예 시간이 지나면 남은 호출을 취소합니다.
