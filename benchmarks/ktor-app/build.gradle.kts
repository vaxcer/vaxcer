plugins {
    alias(libs.plugins.kotlin.serialization)
    id("vaxcer.kotlin-app")
}
dependencies {
    implementation(platform(libs.ktor.bom))
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    runtimeOnly(libs.logback.classic)
}
application { mainClass.set("bench.KtorBenchKt") }
