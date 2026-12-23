plugins {
    id("vaxcer.kotlin-library")
    id("vaxcer.publish")
}

description = "Dependency injection, application profiles, configuration binding, and messaging contracts"

dependencies {
    api(libs.kotlin.reflect)
    api(libs.coroutines.core)
    implementation(libs.classgraph)
    implementation(platform(libs.jackson.bom))
    implementation(libs.jackson.core)
    implementation(libs.tomlj)
    implementation(libs.slf4j.api)
    testImplementation(libs.coroutines.test)
}
