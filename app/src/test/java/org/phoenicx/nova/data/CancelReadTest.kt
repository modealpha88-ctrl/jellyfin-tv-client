package org.phoenicx.nova.data

import java.net.ServerSocket
import java.net.InetAddress
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class CancelReadTest {
    @Test fun cancellingSearchInterruptsBlockedHttpRead() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 3000
            val call = OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/").build())
            val job = launch(Dispatchers.IO) { call.readResponse { it.body?.string() } }
            server.accept().use {
                withTimeout(2000) { job.cancelAndJoin() }
                assertTrue(call.isCanceled())
            }
        }
    }
}
