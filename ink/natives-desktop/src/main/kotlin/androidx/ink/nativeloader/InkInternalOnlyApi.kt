package androidx.ink.nativeloader

/**
 * Marks declarations that are part of the Ink internal-only cross-package API.
 * Clients outside Ink should not use these APIs.
 */
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.FUNCTION)
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "These APIs should only be used for cross-package access to internals within Ink.",
)
public annotation class InkInternalOnlyApi
