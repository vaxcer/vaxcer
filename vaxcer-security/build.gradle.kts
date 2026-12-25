plugins {
    id("vaxcer.kotlin-library")
    id("vaxcer.configuration-metadata")
    id("vaxcer.publish")
}

ksp {
    arg("vaxcer.bind.org.vaxcer.security.SecurityProperties", "vaxcer.security")
    arg("vaxcer.key.vaxcer.security.enabled", "kotlin.Boolean")
    arg("vaxcer.bind.org.vaxcer.security.SessionProperties", "vaxcer.session")
    arg("vaxcer.key.vaxcer.session.enabled", "kotlin.Boolean")
    arg("vaxcer.bind.org.vaxcer.security.CsrfProperties", "vaxcer.csrf")
    arg("vaxcer.key.vaxcer.csrf.enabled", "kotlin.Boolean")
    arg("vaxcer.bind.org.vaxcer.security.FormLoginProperties", "vaxcer.form-login")
    arg("vaxcer.key.vaxcer.form-login.enabled", "kotlin.Boolean")
}

description = "Bearer JWT authentication, form login, route authorization, HTTP sessions, and CSRF protection for Vaxcer"

dependencies {
    api(project(":vaxcer-web"))
    implementation(libs.nimbus.jose.jwt)
    implementation(libs.bcrypt)
    // Only RedisSessionStore uses it. Applications that use that class add vaxcer-data-redis.
    compileOnly(project(":vaxcer-data:vaxcer-data-redis"))
}
