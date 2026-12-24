package bench

import kotlinx.serialization.Serializable
import org.vaxcer.runVaxcer
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.http.HttpResponse
import kotlinx.coroutines.delay

class VaxcerBench

@Serializable
data class Message(val message: String)
@Serializable
data class UserView(val id: Long, val name: String, val q: String)

@Controller
class BenchController {
    @GetMapping("/plaintext")
    fun plaintext(): String = "Hello, World!"

    @GetMapping("/json")
    fun json(): Message = Message("Hello, World!")

    @GetMapping("/users/{id}")
    fun user(@PathVariable id: Long, @RequestParam q: String): UserView = UserView(id, "user-$id", q)

    @GetMapping("/delay")
    suspend fun delayed(): String {
        delay(10)
        return "done"
    }
}

fun main() {
    val probeBody = System.getenv("VAXCER_BENCH_PROBE_BODY")
    require(probeBody == null || probeBody == "buffered" || probeBody == "streaming") {
        "VAXCER_BENCH_PROBE_BODY must be buffered or streaming"
    }
    runVaxcer<VaxcerBench> {
        port = System.getenv("PORT")?.toInt() ?: 8080
        if (probeBody != null) routes {
            post("/body-probe", streamingBody = probeBody == "streaming") { HttpResponse.ok("ok") }
        }
    }.awaitTermination()
}
