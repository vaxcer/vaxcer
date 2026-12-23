---
description: GitHub에서 Gradle 또는 Maven 템플릿으로 저장소를 만들고 /hello 응답을 확인하는 방법
---

# GitHub 템플릿으로 프로젝트 만들기

Gradle과 Maven 템플릿에는 `GET /hello`에 JSON으로 응답하는 Kotlin 앱이 들어 있습니다. 두 템플릿 모두 Maven Central에 배포된 vaxcer를 사용합니다. 예제 코드를 추가할 때는 [정식 릴리스 문서](https://vaxcer.org/guide/getting-started)에서 `import`할 패키지 이름을 확인하세요.

## 저장소 만들기

1. GitHub에 로그인하고 [Gradle 템플릿](https://github.com/vaxcer/gradle-template) 또는 [Maven 템플릿](https://github.com/vaxcer/maven-template)을 여세요.
2. **Use this template**에서 **Create a new repository**를 선택하세요.
3. 저장소 소유자와 이름, 공개 범위를 정하고 **Create repository from template**을 클릭하세요.
4. 새 저장소를 복제하고 터미널에서 프로젝트 루트로 이동하세요.

## 서버 실행하기

JDK 25를 설치하고 `JAVA_HOME`을 JDK 설치 경로로 설정하세요. Gradle과 Maven은 따로 설치할 필요가 없습니다.

프로젝트 루트에서 템플릿과 운영체제에 맞는 명령을 실행하세요. 처음 실행할 때 빌드 도구와 의존성을 내려받습니다.

| 템플릿 | macOS · Linux | Windows PowerShell |
| --- | --- | --- |
| Gradle | `./gradlew run` | `.\gradlew.bat run` |
| Maven | `./mvnw compile exec:java` | `.\mvnw.cmd compile exec:java` |

서버 시작 로그에 포트 번호 `8080`이 표시되면 브라우저에서 `http://localhost:8080/hello`를 여세요. 다음 JSON 응답을 확인하세요.

```json
{"message":"Hello, Vaxcer!"}
```

서버를 종료하려면 터미널에서 Ctrl+C를 누르세요.

## 응답 바꾸기

`src/main/kotlin/com/example/HelloController.kt`에서 `Hello, Vaxcer!`를 `Hello, Kotlin!`으로 바꾸세요. 서버를 다시 실행하고 브라우저를 새로고침하면 `message` 값이 `Hello, Kotlin!`으로 바뀝니다.

## 라이선스

새 저장소에는 템플릿의 `LICENSE` 파일도 복사됩니다. 템플릿 코드 전체나 상당 부분을 복사하거나 배포할 때는 [MIT 라이선스](https://opensource.org/license/mit)에 따라 저작권 고지와 사용 허가 문구를 포함하세요. 직접 작성한 코드에는 다른 라이선스를 적용할 수 있습니다.
