package org.phoenicx.nova.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MegaPlayTicketResolverTest {
    private val displayed = "11111111111111111111111111111111"
    private val linked = "22222222222222222222222222222222"

    @Test
    fun requestsTicketForNativeSourceReturnedByMegaPlay() = runBlocking {
        val requests = mutableListOf<Pair<String, String>>()
        val resolver = MegaPlayTicketResolver { method, path ->
            requests += method to path
            if (method == "GET") """{"Local":true,"NativeSource":"$linked"}"""
            else """{"Ticket":"fixture-ticket"}"""
        }

        assertEquals("fixture-ticket", resolver.resolve(displayed))
        assertEquals(
            listOf(
                "GET" to "/MegaPlayWeb/Playback/$displayed",
                "POST" to "/MegaPlayWeb/Playback/$linked/External",
            ),
            requests,
        )
    }

    @Test
    fun usesDisplayedItemWhenNoAlternateNativeSourceIsSet() = runBlocking {
        val resolver = MegaPlayTicketResolver { method, path ->
            if (method == "GET") """{"Local":true,"NativeSource":null}"""
            else {
                assertEquals("/MegaPlayWeb/Playback/$displayed/External", path)
                """{"Ticket":"fixture-ticket"}"""
            }
        }

        assertEquals("fixture-ticket", resolver.resolve(displayed))
    }

    @Test
    fun skipsTicketForBrowserOnlyProvider() = runBlocking {
        val resolver = MegaPlayTicketResolver { method, _ ->
            assertEquals("GET", method)
            """{"Local":false,"NativeLink":true,"NativeSource":"$linked","Providers":[{"Available":true}]}"""
        }

        assertEquals(
            "MegaPlay does not offer an external stream for this item.",
            failureMessage(resolver),
        )
    }

    @Test
    fun reportsTicketFailureWithoutEchoingServerResponse() = runBlocking {
        val resolver = MegaPlayTicketResolver { method, _ ->
            if (method == "GET") """{"Local":true}"""
            else throw ApiException("sensitive response text", 403)
        }

        assertEquals("MegaPlay ticket request failed (HTTP 403).", failureMessage(resolver))
    }

    @Test
    fun rejectsAnInvalidNativeSourceWithoutRequestingATicket() = runBlocking {
        val resolver = MegaPlayTicketResolver { method, _ ->
            assertEquals("GET", method)
            """{"Local":true,"NativeSource":"../../not-an-item"}"""
        }

        assertEquals("MegaPlay returned an invalid native item ID.", failureMessage(resolver))
    }

    private suspend fun failureMessage(resolver: MegaPlayTicketResolver): String? {
        val failure = runCatching { resolver.resolve(displayed) }.exceptionOrNull()
        assertTrue(failure is MegaPlayPlaybackException)
        return failure?.message
    }
}

