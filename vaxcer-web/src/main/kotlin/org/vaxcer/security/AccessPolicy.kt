package org.vaxcer.security

/**
 * Sets the access policy of a controller function, or of every function in a controller class.
 * A function annotation replaces the class annotation. A configured rule for the same method and path takes precedence.
 * The security module validates scopes and roles at startup.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
public annotation class AccessPolicy(
    val access: AccessMode,
    val scopes: Array<String> = [],
    val roles: Array<String> = [],
)

public enum class AccessMode { PUBLIC, AUTHENTICATED, REQUIRE }
