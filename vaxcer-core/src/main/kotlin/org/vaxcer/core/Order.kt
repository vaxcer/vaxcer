package org.vaxcer.core

/**
 * Sets the execution order among Vaxels of the same kind, such as filters or interceptors. Lower values run first. The default is zero.
 * Annotate the class with [Order] or implement [Ordered]. [Ordered] takes precedence when both are present.
 * On an [EventListener] function, [Order] sets that listener's order and takes precedence over the class order.
 * It has no effect on other functions. vaxcer-ksp reports a compile-time warning for them.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class Order(val value: Int)

public interface Ordered {
    public val order: Int

    public companion object {
        public const val HIGHEST: Int = Int.MIN_VALUE
        public const val LOWEST: Int = Int.MAX_VALUE
        public const val DEFAULT: Int = 0

        public fun orderOf(instance: Any): Int =
            (instance as? Ordered)?.order
                ?: instance::class.java.getAnnotation(Order::class.java)?.value
                ?: DEFAULT
    }
}

/** Sorts by [Ordered.orderOf], preserving the original order for ties. */
public fun <T : Any> Iterable<T>.sortedByOrder(): List<T> = sortedBy { Ordered.orderOf(it) }
