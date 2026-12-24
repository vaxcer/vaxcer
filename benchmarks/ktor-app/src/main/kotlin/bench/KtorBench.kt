package bench

import kotlinx.serialization.Serializable
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.delay

@Serializable
data class Message(val message: String)
@Serializable
data class UserView(val id: Long, val name: String, val q: String)

fun main() {
    embeddedServer(Netty, port = System.getenv("PORT")?.toInt() ?: 8080) {
        install(ContentNegotiation) { json() }
        routing {
            get("/plaintext") { call.respondText("Hello, World!", ContentType.Text.Plain) }
            get("/json") { call.respond(Message("Hello, World!")) }
            get("/users/{id}") {
                val id = call.parameters["id"]!!.toLong()
                call.respond(UserView(id, "user-$id", call.request.queryParameters["q"]!!))
            }
            get("/delay") {
                delay(10)
                call.respondText("done")
            }
        }
    }.start(wait = true)
}
