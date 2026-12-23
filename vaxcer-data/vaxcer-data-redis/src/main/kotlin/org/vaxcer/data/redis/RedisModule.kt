package org.vaxcer.data.redis

import org.vaxcer.core.VaxcerModule
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.core.container.VaxelCreationException
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.core.container.InjectionPoint

/** Registers [Redis] and [RedisOperations] when a URL is set. By default, verifies connectivity at startup. */
public class RedisModule : VaxcerModule {
    override val name: String = "redis"

    override fun configure(container: VaxelContainer) {
        val environment = container.environment
        if (!container.hasModuleProperty(name, "vaxcer.data.redis.url")) return

        container.register(VaxelDefinition("redis", Redis::class, fallback = true, source = "vaxcer-data-redis") {
            try {
                Redis(
                    environment.bind<RedisProperties>("vaxcer.data.redis"),
                    failFast = environment.property<Boolean>("vaxcer.data.redis.fail-fast") ?: true,
                )
            } catch (e: IllegalStateException) {
                throw VaxelCreationException(e.message ?: "Could not connect to Redis", e)
            }
        })
        container.register(VaxelDefinition("redisOperations", RedisOperations::class, fallback = true, source = "vaxcer-data-redis") { resolver ->
            RedisOperations(resolver.resolve(InjectionPoint(Redis::class))!!)
        })
        container.register(VaxelDefinition("redisHealthIndicator", RedisHealthIndicator::class, source = "vaxcer-data-redis") { resolver ->
            RedisHealthIndicator(resolver.resolve(InjectionPoint(Redis::class))!!)
        })
    }
}
