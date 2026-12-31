# Contributing to vaxcer

## Build and test

Use JDK 25 to build the framework. From the repository root, run the Gradle wrapper.

```sh
./gradlew build
```

The build runs the tests and checks each library module's public binary interface (ABI) against its checked-in `api/*.api` file.

To test one module while you work, run its `test` task. For example, this command runs the web module's tests.

```sh
./gradlew :vaxcer-web:test
```

If your change depends on reflection, resources, or code generation, also run the native image check. It requires Docker and takes several minutes.

```sh
docker build -f samples/native-check/Dockerfile -t vaxcer-native-check .
docker run --rm vaxcer-native-check
```

## What to test

Limit unit tests to core framework logic. Test decisions that affect callers, such as which route handles a request or whether a failed transaction rolls back. Include a boundary or failure case when it changes the expected result.

Name the test for its condition and expected behavior. In [RouterTest](vaxcer-web/src/test/kotlin/org/vaxcer/web/routing/RouterTest.kt), `when only GET is registered then HEAD uses the GET route` checks which route the caller receives. For several cases that share a condition, use a JUnit `@Nested` class to state it once.

Use a real value or an in-memory fixture when it is enough to exercise the rule. Use a test double at an external boundary. For example, [DatabaseClientTest](vaxcer-data/src/test/kotlin/org/vaxcer/data/DatabaseClientTest.kt) uses a mock connection to check that rollback happens before close.

## Kotlin naming conventions

Use English for identifiers, comments, KDoc, test names, and framework messages. Use the same domain terms in code and documentation.

| Declaration | Convention | Examples |
| --- | --- | --- |
| Classes, interfaces, and objects | Use `UpperCamelCase`. Name the concept or role. | `Router`, `RouteHandler`, `PathDecoder` |
| Functions | Use `lowerCamelCase`. Name the action. | `match`, `splitPath` |
| Parameters, local variables, and properties | Use `lowerCamelCase`. Name the value. Use a plural noun for a collection. | `rawPath`, `segments` |
| Boolean properties and functions | Use a name that reads as a condition. | `isNullable`, `hasDefault` |
| Numeric quantities | Include the unit when the type alone does not express it. | `timeoutNanos`, `maxBytes` |
| Compile-time constants and enum entries | Use uppercase letters and separate words with underscores. | `HttpHeaders.CONTENT_TYPE`, `StandardHttpStatus.NOT_FOUND` |

For a file with one main type, use the type name as the file name, as in `Router.kt`. Name its test class and file after the subject, as in `RouterTest.kt`.

## Change a public API

Library modules use Kotlin's explicit API mode. Declare the visibility and return type of each public API.

If the ABI check reports a difference, review the affected declaration. If the change is intentional, regenerate the ABI files.

```sh
./gradlew updateKotlinAbi
```

Review the changes to `api/*.api`, run `./gradlew build` again, and commit the updated files with the code change.

## Update documentation

Follow the [Toss Technical Writing Guide](https://technical-writing.dev/) for both Korean and English documentation. Write the README, guides, and API reference for `main`. When you change an API, check both languages against your working tree.

Describe how each feature works. Use the release notes to explain when a feature was added or how to upgrade. Use the target release version in dependency examples. To run an example against the current source, [include the local checkout](docs/en/guide/getting-started.md#build-from-source).

Each push to `main` updates the development guides in [English](https://vaxcer.org/dev/en/) and [한국어](https://vaxcer.org/dev/). Use the version menu to open the stable guides in the same language.

The site root serves the stable guides and CLI archives. Both come from the same commit.

- When you push a stable `vX.Y.Z` tag and the upload to the Central Portal succeeds, CD deploys that tag.
- When you push to `main`, CD deploys the highest stable tag, even if the upload of that tag failed.

Snapshot and prerelease uploads do not change the site. To upload a snapshot, run CD manually on `main`.

Publish the uploaded libraries in the Central Portal. Until Maven Central serves them, projects that the new CLI creates cannot download vaxcer. To deploy the site again, rerun the `build-docs` job in the latest CD run for `main`.

To check the documentation, use Node.js 24 and build the site. The build fails on links to missing pages. It does not check heading anchors.

```sh
cd docs
npm ci
npm run build
```

## Review compatibility before a release

Use the [compatibility policy](docs/en/reference/compatibility.md) when you prepare the release notes.

- [ ] Review the ABI diff and check existing Kotlin calls for overload ambiguity.
- [ ] List deprecated or removed APIs, their replacements, and the announcement and removal versions.
- [ ] For package moves or module mergers, show how to update imports and dependencies. List what to recompile.
- [ ] Document renamed keys, environment variables, module coordinates, and changes to the minimum JDK, Kotlin, or KSP version.
- [ ] Explain any exception to the notice period and the action users must take. Check both languages.

## Commit your changes

Split your work into the smallest functional, logical units. Keep code and the tests or documentation it needs in the same commit. If possible, sign off each commit with `-s`. This option adds a `Signed-off-by` line with your Git name and email address.

```sh
git commit -s
```

## Open a pull request

Select your branches on GitHub. To open the pull request form with a template, add its filename to the compare URL, as in `/compare/main...my-branch?quick_pull=1&template=with_issue.md`.

- With a related issue, use [with_issue.md](.github/PULL_REQUEST_TEMPLATE/with_issue.md). Under `Related issue`, enter the issue number or URL.
- Without a related issue, use [without_issue.md](.github/PULL_REQUEST_TEMPLATE/without_issue.md). Under `Motivation`, explain what prompted the change.

In both templates, summarize the change and list the checks you ran and their results. CI runs the Gradle build, the documentation build, and the native image check on each pull request.

Use the [security policy](SECURITY.md) to report a vulnerability privately.

The [Contributor Code of Conduct](CODE_OF_CONDUCT.md) describes the community standards and how to report a concern.
