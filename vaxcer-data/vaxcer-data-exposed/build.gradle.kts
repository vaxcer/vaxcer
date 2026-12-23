plugins {
    id("vaxcer.kotlin-library")
    id("vaxcer.publish")
}

description = "Exposed R2DBC adapter for Vaxcer"

dependencies {
    api(project(":vaxcer-data"))
    api(libs.exposed.r2dbc)

    testImplementation(libs.r2dbc.h2)
}
