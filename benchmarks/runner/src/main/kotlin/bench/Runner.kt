package bench

import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.time.LocalDate
import java.util.Locale

data class Target(val key: String, val name: String, val app: String)
data class Scenario(val name: String, val path: String, val connections: Int)
data class Row(val target: String, val scenario: Scenario, val result: LoadResult, val cpuMicrosPerRequest: Double)

private val TARGETS = listOf(
    Target("vaxcer", "vaxcer", "vaxcer-app"),
    Target("ktor", "Ktor (Netty)", "ktor-app"),
    Target("spring", "Spring WebFlux", "webflux-app"),
)

private val SCENARIOS = listOf(
    Scenario("plaintext", "/plaintext", 128),
    Scenario("json", "/json", 128),
    Scenario("path+query+json", "/users/42?q=hello", 128),
    Scenario("delay 10ms (suspend)", "/delay", 1000),
)

/**
 * Arguments: `--duration 10 --warmup 5 --threads 4 --targets vaxcer,ksp --out build/benchmarks/ksp.md`
 */
fun main(args: Array<String>) {
    val options = args.toList().chunked(2).associate { (k, v) -> k.removePrefix("--") to v }
    val duration = options["duration"]?.toInt() ?: 10
    val warmup = options["warmup"]?.toInt() ?: 5
    val threads = options["threads"]?.toInt() ?: 6
    require(duration > 0 && warmup >= 0 && threads > 0) { "Duration and threads must be positive. Warm-up must be nonnegative." }
    val out = File(options["out"] ?: "build/benchmarks/run-${System.currentTimeMillis()}.md")
    val scenarios = options["path"]?.let { path ->
        listOf(SCENARIOS.singleOrNull { it.path == path } ?: error("Unknown benchmark path '$path'. Select one of ${SCENARIOS.joinToString { it.path }}."))
    } ?: SCENARIOS
    val targets = options["targets"]?.split(",")?.map { key ->
        if (key.equals("ksp", ignoreCase = true)) Target("ksp", "vaxcer (KSP)", "vaxcer-ksp-app")
        else TARGETS.singleOrNull { it.name.startsWith(key, ignoreCase = true) }
            ?: error("Unknown benchmark target '$key'. Use vaxcer, ksp, ktor, or spring.")
    }?.distinct() ?: TARGETS

    val rows = mutableListOf<Row>()
    val startup = mutableMapOf<String, Long>()
    val memory = mutableMapOf<String, Long>()
    LoadGenerator(threads).use { load ->
        for (target in targets) {
            val port = ServerSocket(0).use { it.localPort }
            val script = File("benchmarks/${target.app}/build/install/${target.app}/bin/${target.app}")
            require(script.exists()) { "Missing $script. Run ./gradlew :benchmarks:runner:bench" }
            val began = System.nanoTime()
            val process = ProcessBuilder(script.absolutePath)
                .apply {
                    environment()["PORT"] = port.toString()
                    environment()["JAVA_HOME"] = System.getProperty("java.home")
                    environment()["JAVA_OPTS"] = "-Xms1g -Xmx1g"
                }
                .redirectErrorStream(true)
                .redirectOutput(File("build/bench-${target.app}.log").apply { parentFile.mkdirs() })
                .start()
            try {
                waitUntilUp(port)
                startup[target.name] = (System.nanoTime() - began) / 1_000_000
                println("== ${target.name} (port $port, startup ${startup[target.name]} ms)")
                for (scenario in scenarios) {
                    if (warmup > 0) load.run("127.0.0.1", port, scenario.path, scenario.connections, warmup)
                    val result = load.run("127.0.0.1", port, scenario.path, scenario.connections, duration) { cpuSeconds(process.pid()) }
                    check(result.requests > 0) { "No requests completed for ${target.name} ${scenario.path}. Errors: ${result.errorCauses}" }
                    val cpuPerRequest = result.serverCpuSeconds * 1e6 / result.requests
                    rows += Row(target.name, scenario, result, cpuPerRequest)
                    println(String.format(Locale.ROOT, "  %-22s %10.0f req/s  p50 %6.2fms  p99 %7.2fms  p99.9 %7.2fms  cpu %5.1fus/req  errors %d",
                        scenario.name, result.rps, result.latency.percentile(0.5), result.latency.percentile(0.99),
                        result.latency.percentile(0.999), cpuPerRequest, result.errors))
                    result.errorCauses.forEach { (cause, n) -> println("      ${n} errors: $cause") }
                }
                memory[target.name] = rssKb(process.pid())
            } finally {
                process.destroy()
                process.waitFor()
            }
        }
    }
    out.parentFile?.mkdirs()
    out.writeText(report(targets, rows, startup, memory, duration, warmup, threads))
    println("Results: ${out.path}")
}

private fun waitUntilUp(port: Int) {
    val deadline = System.nanoTime() + 60_000_000_000L
    while (System.nanoTime() < deadline) {
        try {
            val connection = URI.create("http://127.0.0.1:$port/plaintext").toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 200
            if (connection.responseCode == 200) return
        } catch (_: Exception) {
        }
        Thread.sleep(50)
    }
    error("Server on port $port did not start within 60 seconds")
}

/** Accumulated user and system CPU time. ps uses [[dd-]hh:]mm:ss.ss. */
private fun cpuSeconds(pid: Long): Double {
    val text = ProcessBuilder("ps", "-o", "time=", "-p", pid.toString()).start().inputStream.bufferedReader().readText().trim()
    val (days, rest) = if ("-" in text) text.substringBefore("-").toDouble() to text.substringAfter("-") else 0.0 to text
    return rest.split(":").fold(0.0) { acc, part -> acc * 60 + part.toDouble() } + days * 86_400
}

private fun rssKb(pid: Long): Long =
    ProcessBuilder("ps", "-o", "rss=", "-p", pid.toString()).start().inputStream.bufferedReader().readText().trim().toLongOrNull() ?: 0

private fun command(vararg cmd: String): String =
    runCatching { ProcessBuilder(*cmd).redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim() }.getOrDefault("?")

private fun report(targets: List<Target>, rows: List<Row>, startup: Map<String, Long>, memory: Map<String, Long>, duration: Int, warmup: Int, threads: Int): String {
    val cpu = command("sysctl", "-n", "machdep.cpu.brand_string").ifEmpty { System.getProperty("os.arch") }
    val cores = Runtime.getRuntime().availableProcessors()
    val sb = StringBuilder()
    sb.appendLine("---")
    sb.appendLine("description: Throughput and server CPU usage for Vaxcer, Ktor, and Spring WebFlux")
    sb.appendLine("---")
    sb.appendLine()
    sb.appendLine("# Benchmarks")
    sb.appendLine()
    val keys = targets.joinToString(",") { it.key }
    val probeBody = System.getenv("VAXCER_BENCH_PROBE_BODY")?.takeIf { it == "buffered" || it == "streaming" }
    val prefix = probeBody?.let { "VAXCER_BENCH_PROBE_BODY=$it " }.orEmpty()
    val scenarios = rows.map { it.scenario }.distinct()
    val pathOption = scenarios.singleOrNull()?.let { " --path '${it.path}'" }.orEmpty()
    sb.appendLine("Measured on ${LocalDate.now()}. To repeat the run, set `JAVA_HOME` to JDK ${System.getProperty("java.version")} and run these commands from the repository root.")
    sb.appendLine()
    sb.appendLine("```sh")
    sb.appendLine("./gradlew :benchmarks:runner:installDist " + targets.joinToString(" ") { ":benchmarks:${it.app}:installDist" })
    sb.appendLine("${prefix}benchmarks/runner/build/install/runner/bin/runner --targets $keys --warmup $warmup --duration $duration --threads $threads$pathOption")
    sb.appendLine("```")
    sb.appendLine()
    sb.appendLine("- Environment: $cpu ($cores cores), ${System.getProperty("os.name")} ${System.getProperty("os.version")}, JDK ${System.getProperty("java.version")}")
    sb.appendLine("- Server JVM: `-Xms1g -Xmx1g` with each framework's defaults. The load generator and server share the same CPUs.")
    sb.appendLine("- Load: a Netty client ($threads threads) sends the next request on each keep-alive connection after receiving the response. Warm-up: ${warmup}s. Measurement: ${duration}s.")
    if (targets.any { it.key == "vaxcer" }) sb.appendLine("- The vaxcer target uses reflection for dependency injection and controller calls.")
    if (targets.any { it.key == "ksp" }) sb.appendLine("- The ksp target builds the same Vaxcer controllers with KSP and requires generated definitions.")
    if (targets.any { it.key == "ktor" }) sb.appendLine("- Ktor uses its routing DSL and `ContentNegotiation` with kotlinx.serialization.")
    sb.appendLine("- Server CPU per request is the process CPU time sampled after all connection attempts and before draining, divided by requests sent and completed during the timed window. It includes GC. The load generator shares the machine and can limit throughput.")
    sb.appendLine()
    for (scenario in scenarios) {
        sb.appendLine("## ${scenario.name} (`GET ${scenario.path}`, ${scenario.connections} connections)")
        sb.appendLine()
        sb.appendLine("| Framework | req/s | p50 | p99 | p99.9 | Server CPU per request | Errors |")
        sb.appendLine("|---|---:|---:|---:|---:|---:|---:|")
        for (row in rows.filter { it.scenario == scenario }) {
            val r = row.result
            sb.appendLine(String.format(Locale.ROOT, "| %s | %,.0f | %.2f ms | %.2f ms | %.2f ms | %.1f µs | %d |",
                row.target, r.rps, r.latency.percentile(0.5), r.latency.percentile(0.99), r.latency.percentile(0.999), row.cpuMicrosPerRequest, r.errors))
        }
        sb.appendLine()
    }
    sb.appendLine("## Startup time and memory")
    sb.appendLine()
    sb.appendLine("| Framework | Time to first response | RSS after measurement |")
    sb.appendLine("|---|---:|---:|")
    for (name in startup.keys) {
        sb.appendLine("| $name | ${startup[name]} ms | ${(memory[name] ?: 0) / 1024} MiB |")
    }
    sb.appendLine()
    sb.appendLine("Startup time runs from process launch to the first HTTP 200 response and includes JVM startup.")
    return sb.toString()
}
