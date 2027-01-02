plugins {
    id("vaxcer.kotlin-library")
    id("vaxcer.configuration-metadata")
    id("vaxcer.publish")
}

ksp {
    arg("vaxcer.key.vaxcer.banner.mode", "org.vaxcer.startup.BannerMode")
    arg("vaxcer.key.vaxcer.banner.location", "kotlin.String?")
    arg("vaxcer.key.vaxcer.startup.enabled", "kotlin.Boolean")
    arg("vaxcer.key.vaxcer.startup.exclude", "kotlin.collections.Set<kotlin.String>")
    arg("vaxcer.bind.org.vaxcer.ServerProperties", "vaxcer.server")
    arg("vaxcer.bind.org.vaxcer.VaxcerProperties", "vaxcer")
    arg("vaxcer.bind.org.vaxcer.StaticProperties", "vaxcer.static")
    arg("vaxcer.bind.org.vaxcer.HealthProperties", "vaxcer.health")
    arg("vaxcer.bind.org.vaxcer.HttpClientProperties", "vaxcer.http.client")
    arg("vaxcer.bind.org.vaxcer.mail.MailProperties", "vaxcer.mail")
}

description = "A coroutine-based web framework for Kotlin with an embedded Netty server"

val bannerVersion = mapOf("vaxcerVersion" to version.toString())
tasks.processResources {
    inputs.properties(bannerVersion)
    filesMatching("org/vaxcer/startup/version.txt") { expand(bannerVersion) }
}

dependencies {
    api(project(":vaxcer-core"))
    api(project(":vaxcer-runtime"))
    api(project(":vaxcer-web"))
    implementation(libs.slf4j.api)
    // LogbackDefaults needs the API to compile. Applications can still exclude Logback at runtime.
    compileOnly(libs.logback.classic)
    runtimeOnly(libs.logback.classic)

    api(platform(libs.netty.bom))
    implementation(libs.netty.codec.http)
    implementation(libs.netty.codec.http2)
    // Only applications that enable HTTP/3 need the platform-specific QUIC libraries.
    compileOnly(libs.netty.codec.http3)
    implementation(libs.netty.handler)
    api(libs.netty.transport)
    compileOnly(libs.netty.classes.epoll)
    compileOnly(libs.netty.classes.kqueue)
    compileOnly(libs.netty.classes.io.uring)
    // Include the native libraries so vaxcer.server.transport=auto can select a native transport on supported platforms.
    runtimeOnly(variantOf(libs.netty.native.epoll) { classifier("linux-x86_64") })
    runtimeOnly(variantOf(libs.netty.native.epoll) { classifier("linux-aarch_64") })
    runtimeOnly(variantOf(libs.netty.native.kqueue) { classifier("osx-aarch_64") })
    runtimeOnly(variantOf(libs.netty.native.kqueue) { classifier("osx-x86_64") })

    // Only applications that send zstd responses need the platform-specific zstd libraries.
    compileOnly(libs.zstd.jni)

    compileOnly(libs.jakarta.validation.api)
    // Only applications that use the default SMTP sender need a Jakarta Mail provider.
    compileOnly(libs.jakarta.mail.api)

    testImplementation(libs.logback.classic)
    testImplementation(libs.jakarta.mail.api)
    testImplementation(libs.netty.codec.http3) {
        exclude(group = "io.netty", module = "netty-codec-native-quic")
    }
    testImplementation(libs.zstd.jni)
    testRuntimeOnly(libs.angus.mail)
    // Exercise validator bootstrap with the EL API present and no implementation.
    testRuntimeOnly(libs.jakarta.el.api)
    testImplementation(libs.hibernate.validator)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.mockk)
}
