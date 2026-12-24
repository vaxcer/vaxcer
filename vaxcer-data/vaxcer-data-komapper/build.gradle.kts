plugins {
    id("vaxcer.kotlin-library")
    id("vaxcer.publish")
}

description = "Komapper R2DBC adapter for Vaxcer"

dependencies {
    api(project(":vaxcer-data"))
    api(libs.komapper.r2dbc)
    api(libs.komapper.annotation)
    runtimeOnly(libs.komapper.tx.r2dbc)
    runtimeOnly(libs.komapper.slf4j)

    testImplementation(libs.r2dbc.h2)
    testImplementation(libs.komapper.dialect.h2.r2dbc)
}
