package org.phoenicx.nova.ui.screens

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ProgressiveTest {
    @Test fun slowFirstCatalogDoesNotBlockReadyRows() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val visible = CompletableDeferred<Unit>()
        val seen = mutableListOf<Int>()
        val job = launch {
            progressive(listOf<suspend () -> Int>({ gate.await(); 0 }, { 1 }, { error("offline") })) { i, value ->
                if (value != null) seen += i
                if (i == 1) visible.complete(Unit)
            }
        }
        withTimeout(1500) { visible.await() }
        assertEquals(listOf(1), seen)
        gate.complete(Unit)
        job.join()
        assertEquals(listOf(1, 0), seen)
    }

    @Test fun boundedEmptyTimeoutAndCancellation() = runBlocking {
        var running = 0
        var peak = 0
        val results = mutableMapOf<Int, List<Int>?>()
        progressive(List<suspend () -> List<Int>>(10) { i -> {
            running++
            peak = maxOf(peak, running)
            try { if (i == 0) delay(300) else delay(2); emptyList() }
            finally { running-- }
        } }, timeout = 100) { i, value -> results[i] = value }
        assertEquals(3, peak)
        assertEquals(10, results.size)
        assertNull(results[0])
        assertEquals(emptyList<Int>(), results[1])
        val job = launch {
            progressive(listOf<suspend () -> Int>({ awaitCancellation() })) { _, _ -> fail() }
        }
        yield()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }
}
