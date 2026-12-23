plugins {
    alias(libs.plugins.kotlin.serialization)
    id("vaxcer.kotlin-library")
    id("vaxcer.configuration-metadata")
    id("vaxcer.publish")
}

ksp {
    arg("vaxcer.bind.org.vaxcer.graphql.GraphQlProperties", "vaxcer.graphql")
    arg("vaxcer.bind.org.vaxcer.openapi.OpenApiProperties", "vaxcer.openapi")
    arg("vaxcer.key.vaxcer.openapi.source", "kotlin.String?")
    arg("vaxcer.key.vaxcer.openapi.exclude-paths", "kotlin.collections.Set<kotlin.String>")
    arg("vaxcer.key.vaxcer.openapi.spec-version", "kotlin.String")
}

description = "Request routing, annotated controllers, GraphQL, OpenAPI, JSON binding, and an HTTP client"

kotlin.sourceSets.main { kotlin.srcDir("src/shared/kotlin") }

dependencies {
    api(project(":vaxcer-core"))
    api(project(":vaxcer-runtime"))
    api(libs.coroutines.core)
    implementation(libs.slf4j.api)
    // Only applications that enable GraphQL need the engine and the Flow adapter.
    compileOnly(libs.graphql.java)
    compileOnly(libs.coroutines.reactive)
    // Enable Jakarta Validation when the application includes hibernate-validator.
    compileOnly(libs.jakarta.validation.api)
    compileOnly(libs.kotlinx.serialization.cbor)

    testImplementation(libs.hibernate.validator)
    testImplementation(libs.graphql.java)
    testImplementation(libs.coroutines.reactive)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.serialization.cbor)
}
