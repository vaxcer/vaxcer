package costs

import bench.BackgroundPost
import bench.LoadGenerator
import bench.LoadResult
import jdk.jfr.consumer.RecordedEvent
import jdk.jfr.consumer.RecordingFile
import org.vaxcer.web.server.ServerConfig
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale
import java.util.concurrent.TimeUnit

private fun payload(name: String) = """{"name":"$name"}""".toByteArray()

private val envelopeBytes = payload("").size

// All connections go from one loopback address to one port, so source ports cap them. Fewer ports can be available.
private const val MAX_UPLOADS = 65_535

private fun intProperty(name: String, default: Int, max: Int): Int {
    val value = System.getProperty(name) ?: return default
    return requireNotNull(value.toIntOrNull()?.takeIf { it in 1..max }) {
        "$name must be an integer from 1 to $max, but was \"$value\"."
    }
}

private fun mixedPost(): BackgroundPost {
    val nameBytes = intProperty("costNameBytes", 1 shl 20, ServerConfig().maxContentLength - envelopeBytes)
    val uploads = intProperty("costUploads", 2, MAX_UPLOADS)
    return BackgroundPost("/body", payload("x".repeat(nameBytes)), uploads)
}

private data class Case(
    val name: String,
    val path: String,
    val connections: Int = 32,
    val json: ByteArray? = null,
    val background: BackgroundPost? = null,
)

private fun cases(mixedPost: BackgroundPost) = listOf(
    Case("plaintext", "/plaintext"),
    Case("json", "/json"),
    Case("binding", "/users/42?q=hello"),
    Case("body", "/body", json = payload("Ada")),
    Case("flow", "/flow"),
    Case("suspend", "/delay", connections = 128),
    Case("before", "/plaintext"),
    Case("mixed", "/plaintext", background = mixedPost),
    Case("after", "/plaintext"),
)

private data class Measurement(val name: String, val result: LoadResult, val allocatedBytes: Long)

fun main(args: Array<String>) {
    val (warmup, duration) = args.map(String::toInt)
    require(warmup > 0 && duration > 0) { "Warm-up and duration must be positive." }
    val mixedPost = mixedPost()
    val dir = File("build/benchmarks/http-costs-${System.currentTimeMillis()}").apply { mkdirs() }
    println("Results: ${dir.absolutePath}")
    File(dir, "environment.txt").writeText(
        "${System.getProperty("os.name")} ${System.getProperty("os.arch")}, ${Runtime.getRuntime().availableProcessors()} processors\n" +
            "${System.getProperty("java.vendor")} ${Runtime.version()}\n" +
            "costNameBytes=${mixedPost.json.size - envelopeBytes} costUploads=${mixedPost.connections}\n" +
            "warmup=$warmup duration=$duration\n",
    )
    val summary = File(dir, "summary.csv")
    summary.writeText("mode,scenario,requests,background,req_per_s,bytes_per_req,cpu_us_per_req,p99_ms,p999_ms,gcs,pause_ms,errors\n")
    for (mode in listOf("control", "gc", "profile")) {
        val file = File(dir, "$mode.jfr")
        val measurements = runServer(mode, file, warmup, duration, mixedPost)
        val events = if (mode == "control") emptyList() else RecordingFile.readAllEvents(file.toPath())
        for ((name, result, bytes) in measurements) {
            val window = if (mode == "control") null else events.single {
                it.eventType.name == Window::class.java.name && it.getString("scenario") == name
            }
            val timed = if (window == null) emptyList() else events.filter { it.endTime in window.startTime..window.endTime }
            val gc = if (window == null) "," else {
                val count = timed.count { it.eventType.name == "jdk.GarbageCollection" }
                val pauses = events.filter { it.eventType.name == "jdk.GCPhasePause" }.sumOf {
                    Duration.between(maxOf(window.startTime, it.startTime), minOf(window.endTime, it.endTime)).toNanos().coerceAtLeast(0)
                }
                "$count,${pauses / 1e6}"
            }
            if (mode == "profile") writeSites(File(dir, "$name.tsv"), timed)
            // The mixed run shares one process. It cannot attribute CPU or bytes to the fast requests.
            val costs = if (result.backgroundRequests > 0) "," else String.format(
                Locale.ROOT, "%.1f,%.2f", bytes.toDouble() / result.requests, result.serverCpuSeconds * 1e6 / result.requests,
            )
            val row = "$mode,$name,${result.requests},${result.backgroundRequests},${result.rps},$costs," +
                "${result.latency.percentile(0.99)},${result.latency.percentile(0.999)},$gc,${result.errors}"
            println(row)
            summary.appendText("$row\n")
        }
    }
}

private fun runServer(mode: String, file: File, warmup: Int, duration: Int, mixedPost: BackgroundPost): List<Measurement> {
    val process = ProcessBuilder(
        File(System.getProperty("java.home"), "bin/java").absolutePath, "-Xms512m", "-Xmx512m", "-XX:+UseG1GC",
        "-cp", System.getProperty("java.class.path"), "costs.CostServerKt", mode, file.absolutePath,
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
        val reader = process.inputReader()
        fun receive(prefix: String): String {
            while (true) {
                val line = reader.readLine() ?: error("Server stopped before reporting $prefix")
                if (line.startsWith(prefix)) return line.removePrefix(prefix)
                println(line)
            }
        }
        val port = receive("PORT ").toInt()
        checkPayloads(port, mixedPost)
        val input = process.outputWriter()
        val rows = LoadGenerator(4).use { client ->
            cases(mixedPost).map { case ->
                println("$mode ${case.name}")
                var allocated = 0L
                var start = true
                fun load(seconds: Int, sample: () -> Double) = client.run(
                    "127.0.0.1", port, case.path, case.connections, seconds, case.json, case.background, sample,
                ).also {
                    check(it.errors == 0L && it.requests > 0 && (case.background == null || it.backgroundRequests > 0)) {
                        "Invalid load for ${case.name}: $it"
                    }
                }
                load(warmup) { 0.0 }
                val result = load(duration) {
                    input.write(if (start) "${case.name}\n" else "end\n")
                    input.flush()
                    val (nanos, bytes) = receive("COUNTERS ").split(" ").map(String::toLong)
                    allocated += if (start) -bytes else bytes
                    start = false
                    nanos / 1e9
                }
                Measurement(case.name, result, allocated)
            }
        }
        input.close()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "Server failed to finish $mode." }
        return rows
    } finally {
        if (process.isAlive) process.destroyForcibly().waitFor()
    }
}

private fun checkPayloads(port: Int, mixedPost: BackgroundPost) {
    HttpClient.newHttpClient().use { client ->
        fun send(path: String, json: ByteArray?, status: Int): ByteArray {
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(10)).apply {
                if (json != null) header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json))
            }
            val response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
            check(response.statusCode() == status) { "Unexpected $path status ${response.statusCode()}." }
            return response.body()
        }
        send("/body", payload(" "), 400)
        check(send("/body", mixedPost.json, 200).decodeToString() == "${mixedPost.json.size - envelopeBytes}")
        check(send("/flow", null, 200).size == 8192)
    }
}

private fun writeSites(file: File, events: List<RecordedEvent>) {
    val weights = mutableMapOf<String, Long>()
    for (event in events) {
        if (event.eventType.name != "jdk.ObjectAllocationSample") continue
        val frames = event.stackTrace?.frames.orEmpty()
        val method = (frames.firstOrNull { it.method.type.name.startsWith("org.vaxcer.") } ?: frames.firstOrNull())?.method
        val site = if (method == null) "unknown" else "${method.type.name}.${method.name}"
        val key = "${event.getClass("objectClass").name}\t$site"
        weights.merge(key, event.getLong("weight"), Long::plus)
    }
    check(weights.isNotEmpty()) { "No allocation samples in ${file.name}. Increase costDuration." }
    file.printWriter().use { output ->
        output.println("objectClass\tcaller\tweight")
        weights.entries.sortedByDescending { it.value }.forEach { (key, weight) -> output.println("$key\t$weight") }
    }
}
