// Native image check: ./gradlew :samples:native-check:nativeCompile, or build and run samples/native-check/Dockerfile.
plugins {
    id("vaxcer.kotlin-app")
    id("com.google.devtools.ksp")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.graalvm.native)
}

dependencies {
    implementation(project(":vaxcer"))
    implementation(libs.kotlinx.serialization.cbor)
    ksp(project(":vaxcer-ksp"))
}

application {
    mainClass.set("org.vaxcer.samples.nativecheck.NativeCheckApplicationKt")
}

graalvmNative {
    toolchainDetection.set(false)
    binaries.named("main") {
        imageName.set("native-check")
        mainClass.set("org.vaxcer.samples.nativecheck.NativeCheckApplicationKt")
    }
}
