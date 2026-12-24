package costs

import com.sun.management.OperatingSystemMXBean
import com.sun.management.ThreadMXBean
import org.vaxcer.runVaxcer
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jdk.jfr.Event
import jdk.jfr.Recording
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import java.lang.management.ManagementFactory
import java.nio.file.Path

@Serializable
data class Payload(@field:NotBlank val name: String)

@Controller
class CostController {
    @PostMapping("/body")
    fun body(@RequestBody @Valid payload: Payload): String = payload.name.length.toString()

    @GetMapping("/flow")
    fun stream(): Flow<ByteArray> = flow {
        repeat(8) { emit(ByteArray(1024)) }
    }
}

/** The load generator opens and closes a window after connecting and before draining. */
class Window(@JvmField val scenario: String) : Event()

fun main(args: Array<String>) {
    val (mode, file) = args
    val os = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
    val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
    check(threads.isThreadAllocatedMemorySupported) { "The server JVM cannot measure allocated bytes." }
    threads.isThreadAllocatedMemoryEnabled = true
    check(os.processCpuTime >= 0 && threads.totalThreadAllocatedBytes >= 0) { "Missing process CPU or allocation counter." }
    val app = runVaxcer<CostController> {
        scanPackages += listOf("bench", "costs")
        host = "127.0.0.1"
        port = 0
        ioThreads = 2
    }
    try {
        val recorder = if (mode == "control") null else Recording()
        recorder.use {
            recorder?.apply {
                enable(Window::class.java).withoutStackTrace()
                enable("jdk.GarbageCollection")
                enable("jdk.GCPhasePause").withoutThreshold()
                if (mode == "profile") enable("jdk.ObjectAllocationSample").withStackTrace().with("throttle", "500/s")
                start()
            }
            println("PORT ${app.port}")
            while (true) {
                val scenario = readlnOrNull() ?: break
                val window = if (recorder == null) null else Window(scenario)
                window?.begin()
                println("COUNTERS ${os.processCpuTime} ${threads.totalThreadAllocatedBytes}")
                check(readlnOrNull() == "end") { "Expected the end of the measurement window." }
                println("COUNTERS ${os.processCpuTime} ${threads.totalThreadAllocatedBytes}")
                window?.commit()
            }
            recorder?.stop()
            recorder?.dump(Path.of(file))
        }
    } finally {
        app.stop()
    }
}
