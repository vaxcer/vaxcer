plugins {
    id("vaxcer.kotlin-library")
    id("vaxcer.publish")
}

description = "Dependency injection, application profiles, configuration binding, and messaging contracts"

dependencies {
    api(libs.kotlin.reflect)
    api(libs.coroutines.core)
    api(libs.kotlinx.serialization.json)
    implementation(libs.classgraph)
    implementation(libs.snakeyaml.engine)
    implementation(libs.tomlj)
    implementation(libs.slf4j.api)
    testImplementation(libs.coroutines.test)
}
