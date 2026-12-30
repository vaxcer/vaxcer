plugins {
    alias(libs.plugins.kotlin.serialization)
    id("vaxcer.kotlin-app")
}
dependencies {
    implementation(platform(libs.netty.bom))
    implementation(libs.netty.codec.http)
    implementation(libs.netty.transport)
}
application { mainClass.set("bench.RunnerKt") }

// ./gradlew :benchmarks:runner:bench installs the three apps and benchmarks them in sequence.
tasks.register<JavaExec>("bench") {
    dependsOn(":benchmarks:vaxcer-app:installDist", ":benchmarks:ktor-app:installDist", ":benchmarks:webflux-app:installDist")
    val options = providers.gradleProperty("benchArgs").orNull?.trim()?.split(Regex("\\s+")).orEmpty()
    val targets = options.chunked(2).firstOrNull { it.first() == "--targets" }?.getOrNull(1)
    if ("ksp" in targets.orEmpty().lowercase().split(",")) dependsOn(":benchmarks:vaxcer-ksp-app:installDist")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("bench.RunnerKt")
    workingDir = rootProject.projectDir
    args = options
}

// Keep the validation provider and the profiling harness out of the comparison runner.
val costs = sourceSets.create("costs")
dependencies {
    add(costs.implementationConfigurationName, sourceSets.main.get().output)
    add(costs.implementationConfigurationName, project(":benchmarks:vaxcer-app"))
    add(costs.implementationConfigurationName, project(":vaxcer"))
    add(costs.implementationConfigurationName, libs.hibernate.validator)
}

// Compile the harness during CI without starting a benchmark.
tasks.named("check") { dependsOn(costs.classesTaskName) }

tasks.register<JavaExec>("httpCosts") {
    classpath = costs.runtimeClasspath
    mainClass.set("costs.HttpCostsKt")
    workingDir = rootProject.projectDir
    args(providers.gradleProperty("costWarmup").getOrElse("2"), providers.gradleProperty("costDuration").getOrElse("4"))
    // The harness validates these options and supplies the defaults.
    for (option in listOf("costNameBytes", "costUploads")) {
        providers.gradleProperty(option).orNull?.let { systemProperty(option, it) }
    }
}
