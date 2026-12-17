package org.phoenicx.nova.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SharedReadsTest {
    @Test fun duplicateReadsShareOnlyUntilLastSubscriberLeaves() = runBlocking {
        val reads = SharedReads<String, String>()
        val gate = CompletableDeferred<String>()
        var calls = 0
        suspend fun request(key: String) = reads.get(key) { calls++; gate.await() }
        val a = async(start = CoroutineStart.UNDISPATCHED) { request("accountA") }
        val b = async(start = CoroutineStart.UNDISPATCHED) { request("accountA") }
        val other = async(start = CoroutineStart.UNDISPATCHED) { reads.get("accountB") { "different" } }
        assertEquals("different", other.await())
        a.cancelAndJoin()
        gate.complete("shared")
        assertEquals("shared", b.await())
        assertEquals(1, calls)
        assertEquals("fresh", reads.get("accountA") { "fresh" })
    }

    @Test fun lastCancellationStopsWork() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val reads = SharedReads<String, String>()
        val job = launch {
            reads.get("search") {
                try { started.complete(Unit); awaitCancellation() }
                finally { stopped.complete(Unit) }
            }
        }
        withTimeout(2000) { started.await(); job.cancelAndJoin(); stopped.await() }
        Unit
    }
}
