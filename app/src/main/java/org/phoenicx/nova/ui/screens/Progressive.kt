package org.phoenicx.nova.ui.screens

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal suspend fun <T : Any> progressive(
    tasks: List<suspend () -> T>,
    timeout: Long = 12000,
    publish: (Int, T?) -> Unit,
) = coroutineScope {
    val permits = Semaphore(3)
    tasks.forEachIndexed { index, task ->
        launch {
            val result = permits.withPermit {
                try { withTimeoutOrNull(timeout) { task() } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            ensureActive()
            publish(index, result)
        }
    }
    Unit
}
