---
description: 시작 로그에서 필요한 항목을 선택하고 앱이 준비되면 메시지 추가하기
---

# 시작 로그

`profile.toml`에서 `vaxcer.startup.exclude`에 숨길 시작 로그의 ID를 지정하세요. 예를 들어 다음 설정은 활성 프로필과 라우트 수를 숨깁니다.

```toml
[vaxcer.startup]
exclude = ["profiles", "routes"]
```

같은 섹션에 `enabled = false`를 지정하면 이전 안내 경고를 포함해 시작 로그를 모두 끕니다. 그 밖의 경고, 오류, 액세스 로그, 종료 메시지에는 각각의 로그 설정이 적용됩니다.

## 출력 항목 선택하기 {#entries}

`runVaxcer`는 시작 단계가 끝날 때마다 해당 정보를 기록합니다. HTTP 서버는 워커가 시작되기 전에도 요청을 받을 수 있습니다. 모든 워커가 시작됐는지 확인하려면 `started` 항목을 확인하세요.

| ID | 출력 정보 |
|---|---|
| `application`, `profiles`, `configuration` | 앱 클래스와 Java 버전, 활성 프로필, 설정 파일 이름 |
| `namespace-migration` | [의존성과 import 변경](../reference/releases/v1-5-0)을 안내하는 임시 WARN 로그. 이미 변경한 앱에서도 시작할 때마다 한 번 표시됩니다. |
| `modules`, `discovery` | 자동으로 찾은 확장 모듈과 [KSP 생성 정의](./ksp)를 사용할 때 불러온 정의 수 |
| `vaxels`, `handlers`, `routes` | 초기화 후 Vaxel 수, 생성된 호출 코드를 사용할 때 핸들러 수, HTTP 라우트 수 |
| `server`, `grpc` | HTTP 서버 주소와 전송 방식, 프로토콜, gRPC 전용 포트 또는 공유 포트 |
| `started` | 앱 이름과 시작에 걸린 시간 |

[워커 모드](./application-modes)에서는 HTTP와 gRPC 서버 항목을 생략합니다. `vaxcer { … }`로 만든 독립 서버는 `start()`를 호출할 때 시작 로그를 출력합니다. 이 서버에는 컨테이너와 워커가 없습니다. 독립 셸 명령과 일회성 컨텍스트에서는 시작 로그를 출력하지 않습니다.

## 메시지 추가하기 {#custom}

```kotlin
import org.vaxcer.runVaxcer

class App

fun main() {
    runVaxcer<App> {
        startup {
            remove("configuration")
            entry("region") { "Deployment region: ap-northeast-2" }
            entry("routes") { "HTTP routes: ${it.routeCount}" }
        }
    }.awaitTermination()
}
```

`startup` 블록에서 지정한 `enabled`가 설정 파일보다 우선합니다. `remove`나 `exclude`로 제외한 항목은 같은 ID로 등록해도 출력하지 않습니다. 같은 ID로 `entry`를 여러 번 호출하면 마지막 메시지를 사용합니다. 예제에서는 앱이 준비되면 라우트 수를 한 번 출력합니다.

콜백은 `StartupInfo`로 앱 이름, 프로필, 설정 파일 이름, 모듈 이름, Vaxel 수, 라우트 수, HTTP 포트, 시작에 걸린 시간(밀리초)을 받습니다. 워커 모드에서는 포트가 `null`입니다. 메시지를 생략하려면 `null`을 반환하세요. 인증 정보는 로그에 포함하지 마세요.

여러 앱에서 사용하는 모듈이라면 `org.vaxcer.startup.StartupLogContributor`를 구현한 Vaxel을 등록하세요. 고유한 `id`를 지정하고 `message(info)`에서 메시지를 반환하세요. Vaxcer는 앱에서 등록한 항목을 출력하기 전에 [실행 순서](./di)에 따라 모듈 메시지를 출력합니다. 예를 들어 `GrpcServer`는 `grpc` 항목을 추가합니다.
