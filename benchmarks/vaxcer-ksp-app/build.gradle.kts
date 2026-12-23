plugins {
    alias(libs.plugins.kotlin.serialization)
    id("vaxcer.kotlin-app")
    id("com.google.devtools.ksp")
}

// Use the same controllers and logging configuration as the reflection benchmark.
kotlin.sourceSets.named("main") { kotlin.srcDir("../vaxcer-app/src/main/kotlin") }
sourceSets["main"].resources.srcDir("../vaxcer-app/src/main/resources")

dependencies {
    implementation(project(":vaxcer"))
    ksp(project(":vaxcer-ksp"))
}

application {
    mainClass.set("bench.VaxcerBenchKt")
    applicationDefaultJvmArgs = listOf("-Dvaxcer.di.mode=generated")
}
