plugins {
    id("vaxcer.kotlin-app")
    id("com.google.devtools.ksp")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.graalvm.native)
}

dependencies {
    implementation(project(":vaxcer"))
    ksp(project(":vaxcer-ksp")) // Generate Vaxel definitions at compile time (optional).
}

application {
    mainClass.set("org.vaxcer.samples.hello.HelloApplicationKt")
}

// Set GRAALVM_HOME to the GraalVM installation and run ./gradlew :samples:hello:nativeCompile.
graalvmNative {
    toolchainDetection.set(false)
    binaries.named("main") {
        imageName.set("hello")
        mainClass.set("org.vaxcer.samples.hello.HelloApplicationKt")
    }
}
