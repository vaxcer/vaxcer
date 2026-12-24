---
description: 로컬 셸에서 라우트, 설정 출처, Vaxel 의존성, 상태 검사 결과 확인하기
---

# 애플리케이션 진단

실행 중인 앱에서 요청을 처리할 핸들러와 적용한 설정의 출처를 확인하려면 `vaxcer-shell`을 추가하세요. 이미 [셸 명령](./shell)을 사용한다면 의존성은 그대로 두고 아래 설정만 추가하세요.

```kotlin
dependencies {
    runtimeOnly("org.vaxcer:vaxcer-shell:1.5.0")
}
```

진단 기능은 기본적으로 꺼져 있습니다. 개발 환경의 `profile-dev.toml`에 다음 설정을 추가하세요.

```toml
[vaxcer.devtools]
enabled = true
```

`demo`를 Gradle 프로젝트 이름으로 바꾸세요. macOS와 Linux에서는 다음 명령으로 앱을 설치하고 `dev` 프로필로 실행하세요.

```bash
./gradlew installDist
VAXCER_PROFILES_ACTIVE=dev build/install/demo/bin/demo
```

Windows PowerShell에서는 다음 명령을 실행하세요.

```powershell
.\gradlew.bat installDist
$env:VAXCER_PROFILES_ACTIVE = "dev"
.\build\install\demo\bin\demo.bat
```

대화형 콘솔에서 `runVaxcer`를 사용하면 [로컬 셸](./shell)이 앱의 컨테이너를 공유합니다. `vaxcer.shell.enabled = false`를 명시하면 내장 셸을 시작하지 않습니다.

## 요청 경로 확인하기

```console
vaxcer> routes
vaxcer> routes match GET /users/report
```

앱에 `/users/report`와 `/users/{id}`가 함께 있으면 첫 번째 경로가 일치합니다. `routes match`는 실제 라우터를 사용하며 필터, 인가 정책, 핸들러를 실행하지 않습니다. 경로가 없을 때와 메서드가 허용되지 않을 때를 구분합니다. 워커 모드와 독립 셸에서는 HTTP 경로를 등록하지 않아 조회할 수 없습니다.

## 시작 설정과 의존성 확인하기

| 명령어 | 결과 |
| --- | --- |
| `profiles` | 활성 프로필 |
| `modules` | 시작할 때 불러온 모듈과 각 모듈이 보고한 누락 설정 키 |
| `config explain vaxcer.server.port` | 코드에서 지정한 설정과 외부 설정의 출처를 우선순위순으로 표시합니다. 민감한 값의 노출을 막기 위해 설정값은 출력하지 않습니다. |
| `vaxels` | 등록한 Vaxel의 이름과 선언 타입 |
| `vaxels tree userService` | 컨테이너가 `userService`를 생성할 때 실제로 주입한 의존성 |
| `ksp report` | 스캔한 Vaxel의 생성 방식과 생성 코드 또는 리플렉션으로 호출하는 HTTP 핸들러 수 |

`modules`에 `data (defaults skipped, missing 'vaxcer.data.datasource.url')`이 표시되면 데이터 모듈은 로드됐지만 기본 DB 연결과 상태 검사는 등록되지 않았습니다. DB를 사용하려면 [데이터소스 URL](./data/rdb/)을 설정하고 앱을 다시 시작하세요.

## 모듈별 상태 검사하기

`health`는 등록된 `HealthIndicator`를 실행합니다. `doctor`는 컨테이너와 라우트 등록 결과, 상태 검사와 추가 검사 결과를 함께 표시합니다. 각 검사에 `vaxcer.health.timeout`을 적용합니다. 기본값은 5초입니다.

자체 검사를 추가하려면 위 의존성의 `runtimeOnly`를 `implementation`으로 바꾸고 `DiagnosticCheck`를 Vaxel로 등록하세요.

```kotlin
import org.vaxcer.core.Component
import org.vaxcer.devtools.DiagnosticCheck
import org.vaxcer.devtools.DiagnosticStatus
import java.nio.file.Files
import java.nio.file.Path

@Component
class ExportDirectory : DiagnosticCheck {
    override val name = "export-directory"

    override suspend fun check(): DiagnosticStatus =
        if (Files.isWritable(Path.of("exports"))) DiagnosticStatus.PASS
        else DiagnosticStatus.WARN
}
```
