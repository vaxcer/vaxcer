package org.vaxcer.samples.hello

import kotlinx.serialization.Serializable
import org.vaxcer.core.Repository
import org.vaxcer.core.Service
import org.vaxcer.web.annotation.Blocking
import org.vaxcer.web.annotation.Controller
import org.vaxcer.web.annotation.DeleteMapping
import org.vaxcer.web.annotation.GetMapping
import org.vaxcer.web.annotation.PathVariable
import org.vaxcer.web.annotation.PostMapping
import org.vaxcer.web.annotation.RequestBody
import org.vaxcer.web.annotation.RequestMapping
import org.vaxcer.web.annotation.RequestParam
import org.vaxcer.web.annotation.ResponseStatus
import org.vaxcer.web.error.ResponseStatusException
import org.vaxcer.web.http.HttpStatus
import org.vaxcer.web.http.StandardHttpStatus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@Serializable
data class User(val id: Long, val name: String)

@Serializable
data class CreateUserRequest(val name: String)

@Repository
class UserRepository {
    private val store = ConcurrentHashMap<Long, User>()
    private val seq = AtomicLong()

    suspend fun findById(id: Long): User? = store[id]
    suspend fun findAll(limit: Int): List<User> = store.values.take(limit)
    suspend fun save(name: String): User = User(seq.incrementAndGet(), name).also { store[it.id] = it }
    suspend fun delete(id: Long): Boolean = store.remove(id) != null
}

@Service
class UserService(private val repository: UserRepository) {
    suspend fun find(id: Long): User =
        repository.findById(id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "User $id was not found")
    suspend fun list(limit: Int): List<User> = repository.findAll(limit)
    suspend fun create(req: CreateUserRequest): User = repository.save(req.name)
    suspend fun delete(id: Long) {
        repository.delete(id)
    }
}

@Controller
@RequestMapping("/users")
class UserController(private val userService: UserService) {

    @GetMapping
    suspend fun list(@RequestParam limit: Int = 20): List<User> = userService.list(limit)

    @GetMapping("/{id}")
    suspend fun get(@PathVariable id: Long): User = userService.find(id)

    @PostMapping
    @ResponseStatus(status = StandardHttpStatus.CREATED)
    suspend fun create(@RequestBody req: CreateUserRequest): User = userService.create(req)

    @DeleteMapping("/{id}")
    @ResponseStatus(204)
    suspend fun delete(@PathVariable id: Long) = userService.delete(id)

    /** Use @Blocking to run a blocking handler on the worker pool. Other handlers run on the event loop. */
    @GetMapping("/report")
    @Blocking
    fun report(): String {
        Thread.sleep(100) // Simulate a blocking call such as JDBC.
        return "report"
    }
}
