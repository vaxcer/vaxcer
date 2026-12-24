# syntax=docker/dockerfile:1.7
# Builds samples/native-check as a native executable and runs verify.py against it.
# Run from the repository root:
#   docker build -f samples/native-check/Dockerfile -t vaxcer-native-check . && docker run --rm vaxcer-native-check
FROM ghcr.io/graalvm/native-image-community:25 AS build
RUN microdnf install -y findutils && microdnf clean all
ENV GRAALVM_HOME=${JAVA_HOME}
WORKDIR /src
COPY . .
# Keep the Gradle and Kotlin daemons small so that native-image has enough memory.
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon --console=plain \
    -Dorg.gradle.jvmargs=-Xmx1500m -Pkotlin.compiler.execution.strategy=in-process \
    :samples:native-check:nativeCompile

FROM python:3.15-slim
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/samples/native-check/build/native/nativeCompile/native-check /app/native-check
COPY samples/native-check/verify.py /app/verify.py
CMD ["python3", "/app/verify.py"]
