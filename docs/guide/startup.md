---
description: 시작 로그에서 필요한 항목을 선택하고 앱이 준비되면 메시지 추가하기
---

# 시작 로그

`application.toml`의 `vaxcer.startup.exclude`에 숨길 항목의 ID를 지정하세요. 다음 설정은 활성 프로필과 라우트 수를 숨깁니다.

```toml
[vaxcer.startup]
exclude = ["profiles", "routes"]
```

시작 로그와 네임스페이스 변경 경고를 모두 끄려면 같은 섹션에 `enabled = false`를 설정하세요. 다른 경고와 오류, 액세스 로그, 종료 메시지에는 영향을 주지 않습니다.

## 출력 항목 선택하기 {#entries}

`runVaxcer`는 각 시작 단계가 끝날 때 로그를 남깁니다. 모든 워커가 시작되기 전에도 HTTP 서버는 요청을 받을 수 있습니다. 워커가 모두 시작됐는지는 `started` 항목으로 확인하세요.

| ID | 출력 정보 |
|---|---|
| `application`, `profiles`, `configuration` | 앱 클래스와 Java 버전, 활성 프로필, 설정 파일 이름 |
| `namespace-migration` | [의존성과 import 변경](../reference/releases/v1-5-0)을 알리는 임시 WARN 로그. 변경 후에도 앱을 시작할 때마다 한 번 출력 |
| `modules`, `discovery` | 자동으로 찾은 확장 모듈 이름, [KSP가 생성한 정의](./ksp)를 사용하면 불러온 정의 수 |
| `vaxels`, `handlers`, `routes` | 초기화 후 Vaxel 수, 생성된 호출 코드를 사용할 때 핸들러 수, HTTP 라우트 수 |
| `server`, `grpc` | HTTP 서버 주소와 전송 방식, 프로토콜, gRPC 전용 포트 또는 공유 포트 |
| `started` | 앱 이름과 시작에 걸린 시간 |

[워커 모드](./application-modes)에서는 HTTP와 gRPC 서버 항목을 생략합니다. `vaxcer { … }`로 만든 독립 서버는 `start()`를 호출할 때 시작 로그를 남깁니다. 독립 셸 명령과 일회성 컨텍스트는 시작 로그를 남기지 않습니다.

## 메시지 추가하기 {#custom}

`entry`로 앱이 준비됐을 때 출력할 메시지를 지정하세요. 아래 예제의 라우트 수를 보려면 앞의 `exclude` 목록에서 `routes`를 빼세요.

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

같은 ID로 `entry`를 여러 번 호출하면 마지막 메시지만 사용합니다. `remove`나 `exclude`로 숨긴 항목은 `entry`로 등록해도 출력하지 않습니다. `startup` 블록의 `enabled` 값은 설정 파일보다 우선합니다.

콜백은 `StartupInfo`에서 앱 이름, 프로필, 설정 파일과 모듈 이름, Vaxel 수, 라우트 수, HTTP 포트, 시작에 걸린 시간(밀리초)을 읽을 수 있습니다. 워커 모드에서 포트는 `null`입니다. 메시지를 생략하려면 `null`을 반환하세요. 인증 정보는 기록하지 마세요.

공용 모듈에서는 `org.vaxcer.startup.StartupLogContributor`를 구현한 Vaxel에 고유한 `id`를 지정하고 `message(info)`에서 메시지를 반환하세요. Vaxcer는 [실행 순서](./di)에 따라 모듈 메시지를 먼저 출력한 뒤 앱 메시지를 출력합니다.
