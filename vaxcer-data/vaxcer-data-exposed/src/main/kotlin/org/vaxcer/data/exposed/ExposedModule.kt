package org.vaxcer.data.exposed

import org.vaxcer.core.VaxcerModule
import org.vaxcer.core.container.InjectionPoint
import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.core.container.VaxelDefinition
import org.vaxcer.data.DatabaseClient

public class ExposedModule : VaxcerModule {
    override val name: String = "data-exposed"

    override fun configure(container: VaxelContainer) {
        if (!container.hasModuleProperty(name, "vaxcer.data.datasource.url")) return
        container.register(VaxelDefinition("exposedAdapter", ExposedAdapter::class, fallback = true, source = "vaxcer-data-exposed") { resolver ->
            ExposedAdapter(resolver.resolve(InjectionPoint(DatabaseClient::class))!!)
        })
    }
}
