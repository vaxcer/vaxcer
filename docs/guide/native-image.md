---
description: GraalVM으로 네이티브 실행 파일 빌드하기와 리플렉션 메타데이터 등록하기
---

# 네이티브 이미지

[시작하기 예제](./getting-started)의 `build.gradle.kts`에 [KSP](./ksp)와 GraalVM Native Build Tools 플러그인을 추가하세요. 빌드에는 프레임워크 JAR에 포함된 메타데이터와 KSP가 생성한 앱 메타데이터를 사용합니다. 이 예제에서는 tracing agent를 생략할 수 있습니다.

```kotlin
plugins {
    kotlin("jvm") version "2.5.0"
    id("com.google.devtools.ksp") version "2.3.15"
    id("org.graalvm.buildtools.native") version "1.1.20"
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation("org.vaxcer:vaxcer:1.5.0")
    ksp("org.vaxcer:vaxcer-ksp:1.5.0")
}

graalvmNative {
    toolchainDetection.set(false)
    binaries.named("main") {
        imageName.set("app")
        mainClass.set("com.example.AppKt")
    }
}
```

GraalVM for JDK 25의 설치 경로를 지정한 뒤 실행 파일을 빌드하고 시작하세요.

```bash
export GRAALVM_HOME=/path/to/graalvm-jdk-25
export JAVA_HOME="$GRAALVM_HOME"
./gradlew nativeCompile
./build/native/nativeCompile/app
```

네이티브 실행 파일이 기본 포트에서 실행 중인 상태로 다른 터미널에서 요청을 보내세요.

```sh
curl http://localhost:8080/greet/kim
```

```json
{"message":"hello, kim"}
```

GraalVM 25에서는 `vaxcer-metrics`의 Prometheus 수집 경로와 `vaxcer-security`의 HTTPS 공개 키 조회를 사용할 수 있습니다. 보안 모듈이 JWKS 요청에 필요한 HTTPS URL 프로토콜을 빌드할 때 등록합니다.

네이티브 이미지에서 `vaxcer-data-kafka`를 PLAINTEXT 브로커에 연결해 다음 동작을 확인했습니다.

- KSP로 등록한 구독이 기본 바이트 배열 직렬화로 메시지를 받고 오프셋을 커밋합니다.
- KSP로 등록한 주기 작업에 `KafkaTopicInspector`를 주입해 토픽 ID와 파티션 오프셋을 읽습니다. [주기 작업 등록](./background-jobs#fixed-delay-jobs)

CI는 GraalVM 25 컨테이너에서 `samples/native-check`를 빌드한 뒤 실행 파일에 HTTP 요청을 보내 다음 동작을 검사합니다.

- **문서와 직렬화** — OpenAPI 문서 생성과 어노테이션, Kotlin 컬렉션과 `Pair`·`Triple` 직렬화
- **요청과 응답 본문** — XML·YAML·CBOR·Smile [요청과 응답](./formats), CSV 응답, 파일과 ZIP 다운로드, `View`의 HTML 렌더링
- **서버 동작** — h2c HTTP/2와 동시 스트림 설정, 멀티파트 임시 파일, 스트리밍 본문 읽기 타임아웃, 정적 파일의 `ETag`·`Range`·사전 압축 파일, WebSocket permessage-deflate, 정상 종료

같은 검사를 로컬에서 실행하려면 저장소 루트에서 다음 명령을 실행하세요.

```sh
docker build -f samples/native-check/Dockerfile -t vaxcer-native-check .
docker run --rm vaxcer-native-check
```

## 메타데이터 범위

KSP는 다음 타입을 애플리케이션 메타데이터에 포함합니다.

- 컴포넌트, 컨트롤러, `@ConfigurationProperties` 클래스와 `@Vaxel` 반환 타입
- 핸들러와 `@HttpClient` 메서드의 파라미터 및 반환 타입, 이 타입들의 프로퍼티를 재귀적으로 따라가며 찾은 타입, 봉인 클래스의 하위 타입
- 핸들러 어노테이션 인자에 쓴 클래스. 예: `@ApiResponse(type = Problem::class)`의 `Problem`
- `@HttpClient` 인터페이스 프록시

vaxcer-web은 Jackson이 리플렉션으로 읽는 Kotlin 표준 타입을 메타데이터에 등록합니다. `Pair`, `Triple`, 부호 없는 정수, 범위, `IndexedValue`, `Regex`, `Uuid`, `kotlin.time.Instant`, 표준 라이브러리 내부 컬렉션 구현 클래스입니다. 앱이 실제로 쓰는 타입만 이미지에 포함됩니다.

함수 선언에 드러나지 않는 타입을 리플렉션으로 사용하면 메타데이터를 직접 등록하세요. 예를 들어 `Map<String, Any>`에 담아 보내는 객체나 `Class.forName`으로 불러오는 클래스가 해당합니다. 자체적으로 리플렉션을 쓰는 라이브러리에도 메타데이터가 필요합니다.

메타데이터 파일은 `src/main/resources/META-INF/native-image/`에 `reachability-metadata.json`으로 저장하세요. Native Build Tools의 `metadataRepository`를 활성화할 수도 있습니다.

## 제약

- 클래스패스의 `static/` 아래 파일은 프레임워크가 이미지에 포함합니다. `vaxcer.static.locations`에 다른 `classpath:` 위치를 지정하면 그 경로를 리소스 메타데이터에 등록하세요.
- 클래스패스 스캔을 할 수 없습니다. 생성 정의가 없으면 시작할 때 실패합니다.
- 네이티브 이미지에서 `vaxcer.server.transport = "auto"`는 NIO를 선택합니다. epoll이나 kqueue를 직접 지정할 수도 있습니다. 이 경우 실행할 때마다 네이티브 라이브러리를 임시 파일로 풀기 때문에 시작 시간이 수백 ms 늘어납니다.
- [HTTP/3](./server#http3)를 사용하려면 `netty-codec-http3`를 추가하세요. NIO를 써도 `./gradlew nativeCompile`을 실행할 때 배포 대상에 맞는 `netty-codec-native-quic` JAR이 클래스패스에 있어야 합니다. GraalVM은 이 JAR의 `META-INF/native-image/io.netty/netty-codec-native-quic/jni-config.json`에서 JNI 메타데이터를 읽습니다.
- Logback은 기본 appender(Console, File, RollingFile, Async)를 지원합니다. 다른 appender를 쓰려면 메타데이터를 추가하세요.
- `vaxcer-data`, `vaxcer-data-redis`는 네이티브 이미지에서 검증하지 않았습니다.
