package org.vaxcer.web.mvc

import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HttpParameterConstraintsTest {
    private interface Batch<T> {
        fun save(@Size(min = 2) names: Array<T>)
        fun saveGroups(@Size(min = 2) groups: Array<Array<T>>)
    }

    private class IntegerBatch : Batch<Int> {
        override fun save(names: Array<Int>) {}
        override fun saveGroups(groups: Array<Array<Int>>) {}
        fun save(names: IntArray) {}
        fun save(names: Array<String>) {}
    }

    @Test
    fun `when a handler specializes generic array parameters then it inherits constraints across array dimensions`() {
        val type = IntegerBatch::class
        for ((name, array) in listOf("save" to Array<Int>::class.java, "saveGroups" to Array<Array<Int>>::class.java)) {
            val method = type.java.getDeclaredMethod(name, array)
            val binding = firstConstrainedBinding(httpParameterDeclarations(type, method), listOf("body"))
            assertEquals(Batch::class.java, binding?.method?.declaringClass)
            assertEquals(name, binding?.method?.name)
        }
    }

    @Test
    fun `when an array overload has another element type then it does not inherit the constraint`() {
        val type = IntegerBatch::class
        for (array in listOf(IntArray::class.java, Array<String>::class.java)) {
            val method = type.java.getDeclaredMethod("save", array)
            assertNull(firstConstrainedBinding(httpParameterDeclarations(type, method), listOf("body")))
        }
    }

    private interface Contract {
        fun inherited(page: Int, @NotBlank name: String)
    }

    private class Handlers : Contract {
        fun alone(@NotBlank name: String) {}
        fun besideUnconstrained(page: Int, @NotBlank name: String) {}
        suspend fun direct(@Min(1) page: Int, @NotBlank name: String) {}
        override fun inherited(@Min(1) page: Int, name: String) {}
        fun cascaded(@Valid name: String) {}
    }

    private fun binding(method: String, vararg names: String?): ConstrainedBinding? {
        val handler = Handlers::class.java.declaredMethods.single { it.name == method }
        return firstConstrainedBinding(httpParameterDeclarations(Handlers::class, handler), names.toList())
    }

    @Test
    fun `when only an unsupported parameter is constrained then it is found`() {
        assertEquals(0, binding("alone", null)?.index)
        assertEquals(1, binding("besideUnconstrained", "page", null)?.index)
    }

    @Test
    fun `when supported and unsupported parameters are constrained then the unsupported one takes priority`() {
        assertEquals(1, binding("direct", "page", null)?.index)
        val inherited = binding("inherited", "page", null)
        assertEquals(1, inherited?.index)
        assertEquals(Contract::class.java, inherited?.method?.declaringClass)
    }

    @Test
    fun `when only supported parameters are constrained then the first one is returned`() {
        assertEquals(0, binding("direct", "page", "name")?.index)
    }

    @Test
    fun `when an unsupported parameter is only marked Valid then it is not a constrained binding`() {
        assertNull(binding("cascaded", null))
    }
}
