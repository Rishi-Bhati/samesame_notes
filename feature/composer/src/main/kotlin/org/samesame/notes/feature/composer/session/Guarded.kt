package org.samesame.notes.feature.composer.session

import kotlinx.coroutines.CancellationException

/**
 * Runs [block] and returns its value, or null after [onFailure] when it threw anything but cancellation (which is
 * rethrown). For work started from a view-model scope, where an uncaught exception would crash the app.
 */
internal suspend fun <T : Any> orNullOnFailure(onFailure: (Exception) -> Unit, block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    onFailure(e)
    null
}
