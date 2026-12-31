---
description: 시작 로그에서 필요한 항목을 선택하고 앱이 준비되면 메시지 추가하기
---

# 시작 로그와 배너

시작 로그에서 숨길 항목은 `profile.toml`의 `vaxcer.startup.exclude`에 [ID](#entries)로 지정하세요. 다음 설정은 활성 프로필과 라우트 수를 숨깁니다.

```toml
[vaxcer.startup]
exclude = ["profiles", "routes"]
```

시작 로그를 모두 끄려면 같은 섹션에 `enabled = false`를 설정하세요. 배너와 액세스 로그, 종료 메시지, 다른 경고와 오류는 그대로 출력됩니다.

## 배너 바꾸기 {#banner}

`runVaxcer`는 시작 로그 앞에 vaxcer 로고와 버전을 출력합니다. 다른 배너를 쓰려면 `src/main/resources/banner.txt`를 UTF-8로 저장하세요. 배너에는 다음 세 변수를 쓸 수 있습니다. 다른 변수는 그대로 출력합니다.

```text
${application.name}
vaxcer ${vaxcer.version} | Java ${java.version}
```

`${application.name}`은 `runVaxcer`에 전달한 클래스의 이름입니다. 패키지 이름은 포함하지 않습니다. `vaxcer { … }`로 만든 독립 서버에서는 `Vaxcer`가 들어갑니다.

배너 파일의 위치와 출력 방식을 바꾸려면 `profile.toml`에 다음과 같이 설정하세요.

```toml
[vaxcer.banner]
mode = "log"
location = "classpath:branding/orders.txt"
```

| `mode` | 동작 |
|---|---|
| `console` (기본값) | 표준 출력에 씁니다 |
| `log` | SLF4J 로거에 `INFO` 메시지 하나로 기록합니다 |
| `off` | 배너를 출력하지 않습니다 |

`location`에는 `classpath:` 경로만 지정할 수 있습니다. 지정한 파일이 없으면 앱 시작에 실패합니다. 네이티브 이미지를 빌드할 때는 이 경로를 리소스 메타데이터에 추가하세요. 기본 위치인 `banner.txt`는 추가하지 않아도 됩니다.

[셸 명령](./shell)과 [일회성 작업](./application-modes)은 배너를 출력하지 않습니다. 테스트에서 쓰는 `startTestApplication`도 기본으로 배너를 끕니다.

코드에서 배너를 지정하면 설정 파일과 배너 파일보다 우선합니다.

```kotlin
import org.vaxcer.runVaxcer
import org.vaxcer.startup.BannerMode

class OrdersApplication

fun main() {
    runVaxcer<OrdersApplication> {
        bannerMode = BannerMode.LOG
        banner { name -> "Welcome to $name!" }
    }.awaitTermination()
}
```

`banner` 함수에서 예외가 발생하면 vaxcer는 경고 로그를 남기고 배너 없이 앱을 시작합니다.

## 출력 항목 선택하기 {#entries}

`runVaxcer`는 시작 단계마다 로그를 남깁니다. HTTP 서버는 워커가 모두 시작되기 전부터 요청을 받을 수 있습니다. 앱이 완전히 시작됐는지는 `started` 항목으로 확인하세요.

| ID | 출력 정보 |
|---|---|
| `application`, `profiles`, `configuration` | 앱 클래스와 Java 버전, 활성 프로필, 설정 파일 이름 |
| `modules`, `discovery` | 클래스패스에서 찾은 확장 모듈의 이름, [KSP가 생성한 정의](./ksp)의 수(KSP를 사용할 때만) |
| `vaxels`, `handlers`, `routes` | Vaxel 수, 핸들러 수(KSP가 생성한 호출 코드를 사용할 때만), HTTP 라우트 수 |
| `server`, `grpc` | HTTP 서버의 주소, 전송 방식, 프로토콜과 gRPC 서버의 포트 |
| `started` | 앱 이름과 시작에 걸린 시간 |

[워커 모드](./application-modes)에서는 `handlers`, `routes`, `server`, `grpc` 항목을 출력하지 않습니다. `vaxcer { … }`로 만든 독립 서버는 `start()`를 호출할 때 배너와 시작 로그를 출력합니다. 셸 명령과 일회성 작업은 시작 로그를 남기지 않습니다.

## 메시지 추가하기 {#custom}

앱이 준비됐을 때 출력할 메시지는 `startup` 블록의 `entry`로 추가하세요. 기존 항목의 ID를 쓰면 그 항목의 메시지를 바꿉니다.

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

`remove`나 `vaxcer.startup.exclude`로 숨긴 ID는 `entry`로 등록해도 출력하지 않습니다. 같은 ID로 `entry`를 여러 번 호출하면 마지막 메시지만 출력합니다. `startup` 블록의 `enabled` 값은 설정 파일보다 우선합니다.

`entry`에 전달한 함수는 `StartupInfo`를 받습니다. 여기서 앱 이름, 프로필, 설정 파일과 모듈의 이름, Vaxel 수, 라우트 수, HTTP 포트, 시작에 걸린 시간(밀리초)을 읽을 수 있습니다. 워커 모드에서 포트는 `null`입니다. 메시지를 생략하려면 `null`을 반환하세요. 인증 정보는 기록하지 마세요.

여러 앱이 함께 쓰는 모듈에서 메시지를 추가하려면 `org.vaxcer.startup.StartupLogContributor`를 구현한 Vaxel을 등록하세요. 고유한 `id`를 지정하고 `message(info)`에서 메시지를 반환합니다. 모듈 메시지는 `@Order` 순서대로 앱 메시지보다 먼저 출력합니다.
