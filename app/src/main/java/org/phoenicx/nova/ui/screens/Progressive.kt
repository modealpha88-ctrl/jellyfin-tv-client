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

// Hero and search occupy two extra slots. Prefetch with two rows left.
internal fun tvPageSize(remaining: Int, published: Int, lastVisible: Int): Int =
    if (published == 0 || lastVisible >= published - 1) minOf(remaining, 3) else 0

internal fun tvArtWidth(dp: Int, density: Float, cap: Int): Int =
    (kotlin.math.ceil(dp * density * 1.05f / 48f).toInt() * 48).coerceIn(48, cap)
