package org.vaxcer

import org.vaxcer.core.container.VaxelContainer
import org.vaxcer.web.annotation.Controller
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ControllerDiscoveryTest {
    @Controller("named")
    class NamedController

    @Controller
    data class EqualController(val value: Int)

    @Test
    fun `when controllers compare equal then each annotated instance is selected once`() {
        val first = EqualController(1)
        val second = EqualController(1)
        VaxelContainer().use { container ->
            container.registerClass(NamedController::class)
            container.registerInstance("first", first)
            container.registerInstance("second", second)
            container.refresh()

            val controllers = container.controllers()
            assertEquals(3, controllers.size)
            assertSame(container.get<NamedController>("named"), controllers.filterIsInstance<NamedController>().single())
            val equalControllers = controllers.filterIsInstance<EqualController>()
            assertSame(first, equalControllers[0])
            assertSame(second, equalControllers[1])
        }
    }
}
