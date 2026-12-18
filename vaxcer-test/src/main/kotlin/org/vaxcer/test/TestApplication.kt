package org.vaxcer.test

import org.vaxcer.VaxcerApplication
import org.vaxcer.VaxcerBuilder
import org.vaxcer.runVaxcer
import org.vaxcer.startup.BannerMode
import tools.jackson.databind.json.JsonMapper
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds

/**
 * An application started for a test. By default it uses an ephemeral port and does not install a shutdown hook.
 *
 * ```
 * startTestApplication<App> {
 *     vaxels { replace(PaymentGateway::class, FakePaymentGateway()) }
 * }.use { app ->
 *     app.client.get("/health").expectStatus(200)
 * }
 * ```
 */
public class TestApplication internal constructor(
    public val application: VaxcerApplication,
) : AutoCloseable {
    public val port: Int get() = application.port

    /** Uses the application's JsonMapper. Accessing this client in worker mode throws [IllegalStateException]. */
    public val client: TestClient by lazy {
        TestClient(
            "http://127.0.0.1:${application.port}",
            application.container.getOrNull<JsonMapper>() ?: JsonMapper.builder().findAndAddModules().build(),
        )
    }

    public fun <T : Any> vaxel(type: KClass<T>): T = application.container.get(type)

    public inline fun <reified T : Any> vaxel(): T = vaxel(T::class)

    override fun close() {
        application.stop()
    }
}

public inline fun <reified T : Any> startTestApplication(noinline configure: VaxcerBuilder.() -> Unit = {}): TestApplication =
    startTestApplication(T::class, configure)

/** Defaults to an ephemeral loopback port, no banner or shutdown hook, and a one-second shutdown grace period. Override these in [configure]. */
public fun startTestApplication(application: KClass<*>, configure: VaxcerBuilder.() -> Unit = {}): TestApplication =
    TestApplication(
        runVaxcer(application) {
            host = "127.0.0.1"
            port = 0
            installShutdownHook = false
            shutdownGracePeriod = 1.seconds
            bannerMode = BannerMode.OFF
            configure()
        },
    )
