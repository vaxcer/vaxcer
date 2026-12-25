package org.vaxcer.core.container

import org.vaxcer.core.Component
import org.vaxcer.core.Configuration
import org.vaxcer.core.PostConstruct
import org.vaxcer.core.PreDestroy
import org.vaxcer.core.Primary
import org.vaxcer.core.Qualifier
import org.vaxcer.core.Vaxel
import org.junit.jupiter.api.Test
import kotlin.reflect.KClass
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VaxelContainerTest {

    private fun container(vararg types: kotlin.reflect.KClass<*>) =
        VaxelContainer().apply { types.forEach(::registerClass); refresh() }

    // ---------- Dependency injection ----------

    class Repo
    class Service(val repo: Repo)
    class Controller(val service: Service, val repo: Repo)

    @Test
    fun `when two dependencies request the same component then both receive its singleton`() {
        val c = container(Controller::class, Service::class, Repo::class)
        val controller = c.get<Controller>()
        assertSame(c.get<Service>(), controller.service)
        assertSame(c.get<Repo>(), controller.service.repo)
        assertSame(controller.repo, controller.service.repo)
    }

    @Test
    fun `when an interface has one implementation then lookup returns that instance`() {
        val c = container(MemoryStore::class)
        assertSame(c.get<MemoryStore>(), c.get<Store>())
    }

    // ---------- Candidate selection ----------

    interface Store
    class MemoryStore : Store
    @Primary
    class DiskStore : Store
    class UsesStore(val store: Store)

    @Test
    fun `when multiple implementations include a primary then the primary is injected`() {
        val c = container(MemoryStore::class, DiskStore::class, UsesStore::class)
        assertTrue(c.get<UsesStore>().store is DiskStore)
    }

    class Cache1 : Store
    class Cache2 : Store
    class UsesQualified(@Qualifier("cache2") val store: Store)
    class UsesByName(val cache1: Store)
    class Ambiguous(val store: Store)

    @Component
    @Target(AnnotationTarget.ANNOTATION_CLASS)
    private annotation class Managed

    @Managed
    private annotation class Adapter(val name: String)

    @Adapter("localStore")
    class LocalStore : Store

    @Test
    fun `when a composed annotation names a component then lookup finds it by that name`() {
        val c = container(LocalStore::class)
        assertSame(c.get<LocalStore>(), c.get<Store>("localStore"))
    }

    @Test
    fun `when candidates share a type then qualifiers and parameter names resolve them`() {
        val c = container(Cache1::class, Cache2::class, UsesQualified::class, UsesByName::class)
        assertTrue(c.get<UsesQualified>().store is Cache2)
        assertTrue(c.get<UsesByName>().cache1 is Cache1)
    }

    @Test
    fun `when no candidate has priority then the error lists the competing names`() {
        val e = assertFailsWith<NoUniqueVaxelException> { container(Cache1::class, Cache2::class, Ambiguous::class) }
        assertContains(e.message!!, "cache1")
        assertContains(e.message!!, "cache2")
    }

    class UsesAll(val stores: List<Store>)

    @Test
    fun `when a constructor requests a list then all matching singletons are injected`() {
        val c = container(Cache1::class, Cache2::class, UsesAll::class)
        assertEquals(listOf(c.get<Cache1>(), c.get<Cache2>()), c.get<UsesAll>().stores)
    }

    interface TypedStore<T>
    class TextStore : TypedStore<String>
    class NumberStore : TypedStore<Int>
    class AnyStore<T> : TypedStore<T>
    class UsesTextStores(val stores: List<TypedStore<String>>)

    @Test
    fun `when a list requests type arguments then only implementations with those arguments are injected`() {
        val c = container(TextStore::class, NumberStore::class, UsesTextStores::class)
        assertEquals(listOf(c.get<TextStore>()), c.get<UsesTextStores>().stores)
    }

    @Test
    fun `when a list candidate keeps its own type parameter then startup reports that candidate`() {
        val e = assertFailsWith<VaxelCreationException> { container(TextStore::class, AnyStore::class, UsesTextStores::class) }
        assertContains(e.message!!, "AnyStore")
    }

    class TextIndex(val stores: List<TypedStore<String>>)
    class IndexedNumberStore(val index: TextIndex) : TypedStore<Int>

    @Test
    fun `when a list requests type arguments then implementations with other arguments are not created for it`() {
        val c = container(TextStore::class, IndexedNumberStore::class, TextIndex::class)
        assertEquals(listOf(c.get<TextStore>()), c.get<TextIndex>().stores)
    }

    class NamedTextStores(@Qualifier("numberStore") val stores: List<TypedStore<String>>)

    @Test
    fun `when a qualified list names an implementation with other type arguments then that implementation is not injected`() {
        val c = container(NumberStore::class, NamedTextStores::class)
        assertEquals(emptyList(), c.get<NamedTextStores>().stores)
    }

    class Missing
    class OptionalDeps(val missing: Missing?, val label: String = "default")

    @Test
    fun `when an optional dependency is absent then injection uses null or its declared default`() {
        val c = container(OptionalDeps::class)
        val vaxel = c.get<OptionalDeps>()
        assertNull(vaxel.missing)
        assertEquals("default", vaxel.label)
    }

    class NeedsMissing(val missing: Missing)

    @Test
    fun `when a required dependency is absent then the error identifies the constructor parameter`() {
        val e = assertFailsWith<NoSuchVaxelException> { container(NeedsMissing::class) }
        assertContains(e.message!!, "NeedsMissing")
        assertContains(e.message!!, "missing")
    }

    class ModuleClient
    class NeedsClient(val client: ModuleClient)

    @Test
    fun `when a module skips a type because its property is absent then the error names the property`() {
        fun failure(type: KClass<*>) = assertFailsWith<NoSuchVaxelException> {
            VaxelContainer().apply {
                assertFalse(hasModuleProperty("data", "client.url", ModuleClient::class))
                registerClass(type)
                refresh()
            }
        }.message!!
        assertContains(failure(NeedsClient::class), "client.url")
        assertFalse("@Component" in failure(NeedsClient::class))
        assertFalse("client.url" in failure(NeedsMissing::class))
        assertContains(failure(NeedsMissing::class), "@Component")
    }

    class A(val b: B)
    class B(val c: C)
    class C(val a: A)

    @Test
    fun `when dependencies form a cycle then the error reports the complete cycle`() {
        val e = assertFailsWith<CircularDependencyException> { container(A::class, B::class, C::class) }
        assertContains(e.message!!, "a -> b -> c -> a")
    }

    // ---------- @Configuration / @Vaxel ----------

    class Client(val url: String)
    class Api(val client: Client)

    @Configuration
    class ClientConfig {
        @Vaxel
        fun client(): Client = Client("http://example")

        @Vaxel(name = "api")
        fun createApi(client: Client): Api = Api(client)
    }

    @Test
    fun `when one factory needs another factory result then it receives that result`() {
        val c = container(ClientConfig::class)
        assertEquals("http://example", c.get<Api>().client.url)
        assertTrue("api" in c.vaxelNames)
    }

    @Configuration
    class CountConfig {
        @Vaxel("count")
        fun countValue(): Int = 3
    }

    class Counts(val count: Int, val counts: List<Int>)

    @Test
    fun `when a factory supplies a primitive then injection uses it in place of the fallback`() {
        val c = VaxelContainer().apply {
            registerInstance("defaultCount", 10, fallback = true)
            registerClass(CountConfig::class)
            registerClass(Counts::class)
            refresh()
        }
        assertEquals(3, c.get<Counts>().count)
        assertEquals(listOf(3), c.get<Counts>().counts)
        assertEquals(3, c.get<Number>("count"))
        assertNull(c.getOrNull<Int>("defaultCount"))
    }

    // ---------- Fallback Vaxels ----------

    open class Codec(val name: String)
    class CustomCodec : Codec("custom")

    @Test
    fun `when a user component matches a fallback then only the user component remains`() {
        val c = VaxelContainer().apply {
            registerInstance("defaultCodec", Codec("default"), fallback = true)
            registerClass(CustomCodec::class)
            refresh()
        }
        assertEquals("custom", c.get<Codec>().name)
        assertEquals(1, c.getAll<Codec>().size)
    }

    @Test
    fun `when a fallback has no replacement then lookup returns the fallback`() {
        val c = VaxelContainer().apply {
            registerInstance("defaultCodec", Codec("default"), fallback = true)
            refresh()
        }
        assertEquals("default", c.get<Codec>().name)
    }

    @Test
    fun `when inspecting definitions before refresh then fallback selection runs without creating Vaxels`() {
        val fallback = VaxelDefinition("defaultStore", MemoryStore::class, fallbackFor = Store::class, source = "default") {
            error("The replaced fallback must not be created")
        }
        var created = false
        VaxelContainer().use { container ->
            container.register(fallback)
            assertContains(container.vaxelDefinitions, fallback)
            container.register(VaxelDefinition("store", DiskStore::class) {
                created = true
                DiskStore()
            })
            val selected = container.vaxelDefinitions
            assertTrue(fallback !in selected)
            assertTrue(!created)
            container.refresh()
            assertTrue(created)
            assertEquals(selected, container.vaxelDefinitions)
        }
    }

    // ---------- Lifecycle ----------

    class Events {
        val log = mutableListOf<String>()
    }

    class First(private val events: Events) {
        @PostConstruct
        fun init() { events.log += "first:init" }

        @PreDestroy
        fun shutdown() { events.log += "first:destroy" }
    }

    class Second(private val events: Events, @Suppress("unused") val first: First) : AutoCloseable {
        @PostConstruct
        fun init() { events.log += "second:init" }

        override fun close() { events.log += "second:close" }
    }

    @Test
    fun `when dependent components close then destruction reverses initialization order`() {
        val c = container(Second::class, First::class, Events::class)
        val events = c.get<Events>()
        c.close()
        assertEquals(listOf("first:init", "second:init", "second:close", "first:destroy"), events.log)
    }

    class FailedInitialization : AutoCloseable {
        var closes = 0

        @PostConstruct
        fun initialize(): Unit = error("Cannot initialize")

        override fun close() { closes++ }
    }

    @Test
    fun `a resource whose initializer fails is closed exactly once`() {
        val resource = FailedInitialization()
        VaxelContainer().use { container ->
            container.registerInstance("resource", resource)
            assertFailsWith<VaxelCreationException> { container.refresh() }
        }
        assertEquals(1, resource.closes)
    }

    class FailingFlush(private val events: Events) : AutoCloseable {
        @PreDestroy
        fun flush() {
            events.log += "flush"
            error("Flush failed")
        }

        override fun close() { events.log += "close" }
    }

    @Test
    fun `when a pre-destroy hook fails then the resource still closes`() {
        val c = container(Events::class, FailingFlush::class)
        val events = c.get<Events>()
        c.close()
        assertEquals(listOf("flush", "close"), events.log)
    }

    open class CloseableResource(protected val events: Events) : AutoCloseable {
        @PreDestroy
        override fun close() { events.log += "close" }
    }

    class BufferedResource(events: Events) : CloseableResource(events) {
        @PreDestroy
        fun flush() { events.log += "flush" }
    }

    @Test
    fun `when an annotated close method is inherited then it runs once after the other hook`() {
        val c = container(Events::class, BufferedResource::class)
        val events = c.get<Events>()
        c.close()
        assertEquals(listOf("flush", "close"), events.log)
    }

    class Exploding {
        init { error("boom") }
    }

    @Test
    fun `when a constructor throws then the error identifies the component and preserves the cause`() {
        val e = assertFailsWith<VaxelCreationException> { container(Exploding::class) }
        assertContains(e.message!!, "exploding")
        assertEquals("boom", e.cause?.message)
    }

    @Test
    fun `when refresh fails then the container closes created dependencies once in reverse order`() {
        val events = Events()
        val container = VaxelContainer().apply {
            registerInstance("events", events)
            registerClass(Second::class)
            registerClass(First::class)
            registerClass(Exploding::class)
        }

        assertFailsWith<VaxelCreationException> { container.refresh() }
        val expected = listOf("first:init", "second:init", "second:close", "first:destroy")
        assertEquals(expected, events.log)
        container.close()
        assertEquals(expected, events.log)
    }

    @Test
    fun `when implementations are replaced then injection uses only the supplied instance`() {
        val replacement = MemoryStore()
        val container = VaxelContainer().apply {
            registerClass(Cache1::class)
            registerClass(Cache2::class)
            registerClass(UsesStore::class)
            replace(Store::class, replacement, "replacement")
            refresh()
        }
        assertSame(replacement, container.get<UsesStore>().store)
        assertSame(replacement, container.get<Store>("replacement"))
        assertEquals(listOf(replacement), container.getAll<Store>())
    }

    @Test
    fun `when the container is requested by type or name then both lookups return the same container`() {
        val c = container()
        assertSame(c, c.get<VaxelContainer>())
        assertSame(c, c.get<VaxelContainer>("vaxelContainer"))
    }
}
