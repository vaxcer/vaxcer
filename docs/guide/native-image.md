---
description: GraalVM으로 네이티브 실행 파일 빌드하기와 리플렉션 메타데이터 등록하기
---

# 네이티브 이미지

앱을 JVM 없이 실행되는 네이티브 실행 파일로 빌드하려면 [시작하기 예제](./getting-started)의 `build.gradle.kts`에 [KSP](./ksp)와 GraalVM Native Build Tools 플러그인을 추가하세요. vaxcer와 KSP가 리플렉션 메타데이터를 제공하므로 이 예제에는 GraalVM tracing agent가 필요하지 않습니다.

```kotlin
plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    id("com.google.devtools.ksp") version "2.3.16"
    id("org.graalvm.buildtools.native") version "1.1.21"
    application
}

repositories { mavenCentral() }

kotlin { jvmToolchain(25) }
application { mainClass.set("com.example.AppKt") }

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

다른 터미널에서 요청을 보내세요.

```sh
curl http://localhost:8080/greet/kim
```

```json
{"message":"hello, kim"}
```

## 확인한 기능 {#verified}

CI는 GraalVM 25 컨테이너에서 `samples/native-check`를 빌드한 뒤 실행 파일에 HTTP 요청을 보내 다음 동작을 검사합니다.

- OpenAPI 문서 생성과 어노테이션, Kotlin 컬렉션과 `Pair`, `Triple` 직렬화
- JSON과 CBOR [요청과 응답](./formats), CSV 응답, 파일과 ZIP 다운로드, `View`의 HTML 렌더링
- 암호화하지 않은 HTTP/2(h2c)와 동시 스트림 설정, 스트리밍 본문의 읽기 제한 시간, 정상 종료
- 멀티파트 임시 파일, 정적 파일의 `ETag`와 `Range`, 미리 압축한 파일, WebSocket 압축(permessage-deflate)

같은 검사를 로컬에서 실행하려면 저장소 루트에서 다음 명령을 실행하세요.

```sh
docker build -f samples/native-check/Dockerfile -t vaxcer-native-check .
docker run --rm vaxcer-native-check
```

모듈별로 확인한 범위는 다음과 같습니다. 이 항목은 CI에서 검사하지 않습니다.

| 모듈 | 확인한 범위 |
|---|---|
| `vaxcer-metrics` | Prometheus 수집 경로 |
| `vaxcer-security` | HTTPS 공개 키 조회. HTTPS URL 프로토콜 옵션은 모듈이 추가합니다 |
| `vaxcer-data-kafka` | PLAINTEXT 브로커에서 바이트 배열 메시지 구독과 오프셋 커밋, [주기 작업](./background-jobs#fixed-delay-jobs)에서 `KafkaTopicInspector`로 토픽 ID와 파티션 오프셋 조회 |
| `vaxcer-data`, `vaxcer-data-redis` | 검증하지 않음 |

## 메타데이터 범위

KSP는 다음 타입을 앱 메타데이터에 포함합니다.

- 컴포넌트, 컨트롤러, `@ConfigurationProperties` 클래스와 `@Vaxel` 반환 타입
- 핸들러, `@Command` 함수, `@Select` 메서드, `@HttpClient` 메서드의 파라미터 타입과 반환 타입
- 위 타입의 프로퍼티 타입과 타입 인자, `sealed` 클래스의 하위 타입. 중첩된 타입도 모두 포함
- 핸들러의 어노테이션 인자에 쓴 클래스. 예: `@ApiResponse(type = Problem::class)`의 `Problem`
- 위에서 찾은 `@Serializable` 클래스의 동반 객체
- `@HttpClient` 인터페이스의 프록시

기본 [JSON 코덱](./json)으로 읽고 쓰는 클래스가 있는 모듈에는 직렬화 플러그인을 적용하고, 그 클래스에 `@Serializable`을 붙이세요.

함수 선언에 드러나지 않는 타입을 리플렉션으로 사용하면 메타데이터를 직접 등록하세요. `Map<String, Any>`에 담아 보내는 객체나 `Class.forName`으로 불러오는 클래스가 여기에 해당합니다. 메타데이터는 `src/main/resources/META-INF/native-image/`에 `reachability-metadata.json`으로 저장하세요.

리플렉션을 쓰는 라이브러리에도 메타데이터가 필요합니다. 라이브러리에 메타데이터가 없으면 Native Build Tools의 `metadataRepository`를 켜서 공개된 메타데이터를 찾아보세요.

## 제약

- 클래스패스의 `static/` 아래 파일은 이미지에 자동으로 포함됩니다. `vaxcer.static.locations`에 다른 `classpath:` 위치를 지정하면 그 경로를 리소스 메타데이터에 등록하세요.
- 클래스패스를 스캔할 수 없습니다. KSP가 생성한 Vaxel 정의가 없으면 앱 시작에 실패합니다.
- 네이티브 이미지에서 `vaxcer.server.transport = "auto"`는 NIO를 선택합니다. epoll이나 kqueue를 직접 지정하면 실행할 때마다 네이티브 라이브러리를 임시 파일로 풀기 때문에 시작 시간이 수백 ms 늘어납니다.
- [HTTP/3](./server#http3)를 사용하려면 `netty-codec-http3`와 배포 대상 플랫폼용 `netty-codec-native-quic` JAR을 의존성에 추가하세요. GraalVM이 이 JAR에서 JNI 메타데이터를 읽으므로 NIO를 사용할 때도 빌드 클래스패스에 있어야 합니다.
- 응답을 [zstd](./server#zstd)로 압축하려면 `metadataRepository`에서 `zstd-jni`의 메타데이터를 가져오세요. 이 메타데이터가 없으면 이미지에 zstd 라이브러리가 들어가지 않아 서버가 gzip이나 deflate를 사용합니다.
- Logback appender는 Console, File, RollingFile, Async를 지원합니다. 다른 appender를 쓰려면 메타데이터를 추가하세요.
