---
description: 로컬 셸이나 스크립트에서 Vaxcer 명령 실행하기
---

# 셸 명령

Kotlin 앱에 `vaxcer-shell`을 추가하면 서비스에 명령을 보낼 수 있습니다. 독립 실행 명령은 앱의 설정, 프로필, 생성자 주입을 그대로 사용합니다. HTTP 포트를 열거나 백그라운드 워커를 시작하지 않습니다.

아래 `User` 객체를 JSON으로 출력하려면 [직렬화 플러그인](./json)을 적용하세요.

```kotlin
dependencies {
    implementation("org.vaxcer:vaxcer-shell:1.5.0")
}
```

## 명령 선언하기

애플리케이션 클래스와 같은 패키지나 그 하위 패키지에 `@ShellComponent` 클래스를 만드세요. 명령으로 사용할 공개 함수에 `@Command`를 붙이세요. 경로가 가장 길게 일치하는 명령을 선택하므로 `user`와 `user list`를 함께 등록할 수 있습니다.

```kotlin
package com.example

import org.vaxcer.core.Service
import org.vaxcer.shell.Argument
import org.vaxcer.shell.Command
import org.vaxcer.shell.Option
import org.vaxcer.shell.ShellComponent
import org.vaxcer.shell.runShell
import kotlin.system.exitProcess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.serialization.Serializable

class App

@Serializable
data class User(val id: Long, val name: String)

@Service
class Users {
    private val users = listOf(User(1, "Kim"), User(2, "Lee"))

    suspend fun find(id: Long): User = users.first { it.id == id }
    fun list(limit: Int): Flow<User> = users.take(limit).asFlow()
}

@ShellComponent
class UserCommands(private val users: Users) {
    @Command("user find", description = "Find a user by ID")
    suspend fun find(@Argument id: Long): User = users.find(id)

    @Command("user list")
    fun list(@Option limit: Int = 20): Flow<User> = users.list(limit)
}

fun main(args: Array<String>) {
    exitProcess(runShell<App>(args))
}
```

## 명령 한 번 실행하기

Gradle 앱 이름이 `demo`이고 예제 파일 이름이 `App.kt`라면 메인 클래스를 `com.example.AppKt`로 지정하세요. 배포본을 설치한 뒤 실행 스크립트를 사용하세요. Windows에서는 `gradlew.bat`와 `build\install\demo\bin\demo.bat`를 사용하세요.

```console
$ ./gradlew installDist
$ build/install/demo/bin/demo user find 1 --format json
{"id":1,"name":"Kim"}
$ build/install/demo/bin/demo user list --limit 2
{"id":1,"name":"Kim"}
{"id":2,"name":"Lee"}
```

- `@Argument`는 위치 순서대로 값을 받습니다. `--`로 시작하는 값을 전달하려면 앞에 구분자 `--`를 추가하세요.
- `@Option`은 `--limit 2`와 `--limit=2`를 모두 받습니다. 이름을 직접 정하려면 `@Option("page-size")`를 사용하세요. 불리언 옵션 뒤에 값을 지정하지 않으면 `true`를 사용합니다.
- [요청 파라미터의 문자열 변환 규칙](./controllers)을 사용합니다. 생략한 인자에는 Kotlin 기본값을 적용합니다. 기본값이 없고 `null`을 허용하면 `null`을 전달합니다.
- `--help`와 `user list --help`는 앱 서비스를 생성하지 않고 등록된 선언만 읽습니다. 명령을 실행할 때는 컨테이너를 초기화합니다. 이때 마이그레이션 등 활성화한 시작 작업도 실행합니다.

독립 실행 프로그램의 `main`에서 `runShell`을 한 번 호출하세요. 일회성 명령은 반환값만 표준 출력에 씁니다. 실행 중에는 다른 표준 출력을 임시로 표준 오류에 보냅니다. 함수에서 결과를 반환하세요. 별도의 로그 출력기를 사용한다면 진단 메시지를 표준 오류에 쓰도록 설정하세요. 종료 코드는 성공하면 0, 시작이나 실행에 실패하면 1, 입력이 잘못되면 2입니다.

## 출력 형식 선택하기

`--format text`, `--format table`, `--format json`, `--format ndjson` 중 하나를 지정하세요. 생략하면 단일 값은 텍스트로, `Iterable`은 탭으로 구분한 표로, `Flow`는 NDJSON으로 출력합니다. `Unit`을 반환하면 아무것도 출력하지 않습니다.

셸은 스트림의 각 요소를 받는 즉시 출력합니다. JSON 형식은 모든 요소를 배열 하나에 씁니다. 도중에 오류가 발생하면 배열이 완성되지 않을 수 있습니다. 오래 실행하는 스트림에서 한 줄씩 처리하려면 NDJSON을 사용하세요.

## 로컬 세션 시작하기

```console
$ build/install/demo/bin/demo shell
vaxcer> help user
vaxcer> user find 1
User(id=1, name=Kim)
vaxcer> exit
```

`shell`을 지정하거나 인자를 모두 생략하세요. Tab 키로 자동 완성하고 방향 키로 현재 세션의 명령 기록을 조회할 수 있습니다. Ctrl+C를 누르면 실행 중인 명령을 취소합니다. 명령에서 코루틴 취소에 응답하는 함수를 사용하세요. 세션을 끝내려면 `exit`를 입력하세요.

자동 완성과 Ctrl+C를 사용하려면 대화형 터미널에서 실행하세요. `TERM=dumb`처럼 기능이 제한된 콘솔에서는 운영체제가 이 키 입력을 직접 처리할 수 있습니다.

JDK 25에서 JLine의 네이티브 접근 경고가 표시될 수 있습니다. 클래스패스로 실행하는 앱에서 네이티브 접근을 허용하려면 JVM 옵션에 `--enable-native-access=ALL-UNNAMED`를 추가하세요. 이 옵션은 클래스패스에 있는 모든 라이브러리에 적용됩니다.

## 실행 중인 앱의 서비스 공유하기

`runVaxcer`로 시작하는 앱에서는 `application-dev.toml` 같은 로컬 프로필에 다음 설정을 추가하세요.

```toml
[vaxcer.shell]
enabled = true
```

JVM에 대화형 콘솔이 있으면 셸이 애플리케이션 워커로 시작합니다. 셸은 실행 중인 앱의 Vaxel을 공유합니다. 셸을 끝내도 서버는 계속 실행됩니다. 기본 설정에서는 셸이 꺼져 있습니다. `vaxcer.devtools.enabled`를 켜면 로컬 셸도 켜집니다. 이때 셸만 끄려면 `vaxcer.shell.enabled`를 `false`로 지정하세요. 해당 명령을 실행할 권한이 있는 사용자만 콘솔에 접근할 수 있게 하세요.

앱을 중지하면 실행 중인 명령을 취소합니다. 셸 세션이 5초 안에 끝나지 않으면 경고를 기록하고 앱 종료를 계속합니다.
