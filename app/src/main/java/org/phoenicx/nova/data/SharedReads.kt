package org.phoenicx.nova.data

import kotlinx.coroutines.*

/** Only coalesce identical reads while subscribed. No completed response cache. */
internal class SharedReads<K, V> {
    private class Entry<V>(val task: Deferred<V>, var users: Int = 0)
    private val pending = mutableMapOf<K, Entry<V>>()

    suspend fun get(key: K, read: suspend () -> V): V {
        currentCoroutineContext().ensureActive()
        val entry = synchronized(pending) {
            val active = pending[key]?.takeUnless { it.task.isCompleted }
                ?: Entry(CoroutineScope(Dispatchers.IO).async(start = CoroutineStart.LAZY) { read() })
                    .also { pending[key] = it }
            active.users++
            active
        }
        try {
            return entry.task.await()
        } finally {
            val last = synchronized(pending) {
                entry.users--
                if (entry.users == 0 && pending[key] === entry) pending.remove(key)
                entry.users == 0
            }
            if (last) entry.task.cancel()
        }
    }
}
