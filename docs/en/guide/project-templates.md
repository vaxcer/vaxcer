---
description: Create a GitHub repository from a Gradle or Maven template and check the response at /hello
---

# Create a project from a GitHub template

The Gradle and Maven templates include a Kotlin app that returns JSON for `GET /hello`. Both use a vaxcer release from Maven Central. When you add code from other examples, check the package names in your imports against the [stable guide](https://vaxcer.org/en/guide/getting-started).

## Create a repository

1. Sign in to GitHub and open the [Gradle template](https://github.com/vaxcer/gradle-template) or the [Maven template](https://github.com/vaxcer/maven-template).
2. Select **Use this template**, then **Create a new repository**.
3. Choose the owner, name, and visibility of the repository. Click **Create repository from template**.
4. Clone your new repository and open a terminal in the project root.

## Run the server

Install JDK 25 and set `JAVA_HOME` to the JDK installation directory. You don't need to install Gradle or Maven separately.

From the project root, run the command for your template and operating system. The first run downloads the build tool and project dependencies.

| Template | macOS and Linux | Windows PowerShell |
| --- | --- | --- |
| Gradle | `./gradlew run` | `.\gradlew.bat run` |
| Maven | `./mvnw compile exec:java` | `.\mvnw.cmd compile exec:java` |

When the startup log shows port `8080`, open `http://localhost:8080/hello` in a browser. The server returns this JSON response.

```json
{"message":"Hello, Vaxcer!"}
```

Press Ctrl+C in the terminal to stop the server.

## Change the response

In `src/main/kotlin/com/example/HelloController.kt`, replace `Hello, Vaxcer!` with `Hello, Kotlin!`. Restart the server and refresh the page. The value of `message` changes to `Hello, Kotlin!`.

## License

GitHub copies the template's `LICENSE` file into your repository. If you copy or distribute all or a substantial part of the template code, include the copyright and permission notices as required by the [MIT License](https://opensource.org/license/mit). You can choose a different license for code you write.
