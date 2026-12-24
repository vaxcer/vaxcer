---
description: vaxcer 명령으로 Gradle 프로젝트를 만들고 첫 요청을 보내는 방법
---

# CLI로 Gradle 프로젝트 만들기

`vaxcer new`는 새 디렉터리에 Gradle 래퍼와 빌드 파일, 앱 진입점, 예제 컨트롤러, 설정 파일을 만듭니다. 프로젝트를 만든 뒤에는 CLI 없이 Gradle 래퍼로 앱을 빌드하고 실행할 수 있습니다.

생성한 Gradle 프로젝트에는 [Kotlin 직렬화 플러그인](./json)이 적용되어 있습니다. JSON 요청과 응답에 쓸 클래스에 `@Serializable`을 붙이세요.

Maven을 쓰려면 [GitHub 템플릿](./project-templates)으로 프로젝트를 만드세요.

## CLI 준비

JDK 25를 설치한 뒤 운영체제에 맞는 명령으로 문서 사이트의 CLI 배포본을 설치하세요. 설치 스크립트나 배포 파일을 찾을 수 없거나 현재 작업 중인 CLI를 사용하려면 [소스에서 빌드하세요](#build-from-source).

::: code-group

```bash [macOS · Linux]
curl -fsSL https://vaxcer.org/install.sh -o vaxcer-install.sh && sh vaxcer-install.sh
```

```powershell [Windows PowerShell]
Invoke-RestMethod -Uri https://vaxcer.org/install.ps1 -ErrorAction Stop | Invoke-Expression
```

:::

macOS와 Linux에서는 `~/.local/bin/vaxcer`로 명령을 설치합니다. 설치 후 안내가 나오면 `~/.local/bin`을 `PATH`에 추가하세요. Windows에서는 `%LOCALAPPDATA%\vaxcer\cli\bin`에 설치하고 사용자 `PATH`에 추가하므로 새 터미널을 여세요.

`vaxcer version`으로 CLI 버전을, `vaxcer help`로 명령 목록을 확인합니다. 최신 버전으로 업데이트하려면 설치 명령을 다시 실행하세요.

### 소스에서 빌드하기 {#build-from-source}

vaxcer 저장소 루트에서 CLI를 빌드한 뒤 실행 파일이 있는 디렉터리를 현재 터미널의 `PATH`에 추가하세요.

::: code-group

```bash [macOS · Linux]
./gradlew :vaxcer-cli:installDist
export PATH="$PWD/vaxcer-cli/build/install/vaxcer/bin:$PATH"
```

```powershell [Windows PowerShell]
.\gradlew.bat :vaxcer-cli:installDist
$cliBin = (Resolve-Path '.\vaxcer-cli\build\install\vaxcer\bin').Path
$env:Path = "$cliBin;$env:Path"
```

:::

생성한 앱은 `vaxcer version`에 표시된 버전의 vaxcer를 사용합니다. 스냅샷 버전의 CLI는 `org.vaxcer` 의존성을 조회할 [스냅샷 저장소](./getting-started#development-snapshot)를 추가합니다. 아직 스냅샷을 배포하지 않았다면 앱을 실행하기 전에 [앱의 Gradle 빌드에 로컬 소스를 포함하세요](./getting-started#build-from-source).

## 첫 요청 보내기

프로젝트를 보관할 디렉터리에서 다음 명령을 실행하세요. `vaxcer new`는 프로젝트와 같은 이름의 파일이나 디렉터리가 이미 있으면 해당 경로를 표시하고 중단합니다.

```bash
vaxcer new my-service
cd my-service
./gradlew run
```

Windows PowerShell에서는 마지막 줄 대신 `.\gradlew.bat run`을 실행하세요. 첫 빌드에서 Gradle과 의존성을 다운로드합니다. 기본 앱은 외부 서비스 없이 실행됩니다.

다른 터미널에서 `curl http://localhost:8080/hello`를 실행하거나 브라우저에서 같은 주소를 여세요.

```json
{"message":"Hello, Vaxcer!"}
```

프로젝트 이름은 영문자로 시작하고 영문자, 숫자, 하이픈, 밑줄로 구성하세요. `CON`, `nul` 같은 예약 이름은 어느 운영체제에서도 사용할 수 없습니다. 기본 패키지는 `com.example`입니다. `--package`에는 점으로 구분한 Kotlin 패키지 이름을 지정하세요.

## 기능 선택하기

`vaxcer features`로 기능 목록을 확인하세요. 여러 기능은 쉼표로 구분합니다.

```bash
vaxcer new orders --package com.example.orders --features postgres,redis,security,openapi,ksp
```

CLI는 선택한 의존성과 설정 예제를 추가합니다. 연결 정보는 `src/main/resources/application.toml`에서 지정하세요.

| 기능 | 실행 전 확인할 내용 |
| --- | --- |
| `postgres` | [PostgreSQL](./data/postgresql/)에 `app` 데이터베이스와 사용자를 만들고 `DB_PASSWORD`를 설정한 뒤 데이터 소스 설정의 주석을 해제하세요. |
| `redis` | [Redis](./redis)를 시작하고 Redis 설정의 주석을 해제하세요. |
| `security` | [JWT 인증](./security)은 기본으로 꺼져 있습니다. 발급자, 대상, 공개 키 주소와 라우트 규칙을 지정하고 인증을 켜세요. |
| `openapi` | 앱이 시작되면 [OpenAPI 문서](./openapi)를 `/openapi.json`에서 확인하세요. |
| `ksp` | [KSP](./ksp)가 컴파일할 때 Vaxel 등록 코드와 핸들러 호출 코드를 생성합니다. |
