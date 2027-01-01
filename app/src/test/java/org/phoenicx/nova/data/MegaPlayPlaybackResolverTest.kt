package org.phoenicx.nova.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MegaPlayPlaybackResolverTest {
    @Test fun rejectEmptyMarkersEvenWhenDirectPlayIsAdvertised() {
        fun checkSource(json: String) = requiresWebResolution(org.json.JSONObject(json))
        assertTrue(checkSource("""{"Container":"disc","SupportsDirectPlay":true,"MediaStreams":[],"Size":0}"""))
        assertTrue(checkSource("""{"Container":"text/html"}"""))
        assertTrue(!checkSource("""{"Container":"disc","MediaStreams":[{"Type":"Video"}]}"""))
        assertTrue(!checkSource("""{"Container":"mp4"}"""))
    }

    @Test fun registeredProviderNeedsEmbedWithoutTicket() = runBlocking {
        val resolver = MegaPlayPlaybackResolver { method, _ ->
            assertEquals("GET", method)
            """{"Local":false,"Managed":false,"Providers":[{"Id":"vidora","Available":true,"Clients":["android"],"Url":"https://example.org/movie/1"}]}"""
        }
        assertTrue(runCatching { resolver.resolve(displayed) }.exceptionOrNull() is EmbedRequired)
    }

    @Test fun bingeMoviesUseTrustedOriginOnlyOnce() = runBlocking {
        val resolver = MegaPlayPlaybackResolver { _, _ ->
            """{"Failover":false,"Providers":[
              {"Id":"vidora","Available":true,"Url":"https://vidora.ac/movie/1"},
              {"Id":"bingeapi","Available":true,"Url":"https://bingeapi.st.example.org/embed/movie/1"},
              {"Id":"bingeapi","Available":true,"Url":"https://bingeapi.st/embed/tv/1/0/1"},
              {"Id":"bingeapi","Available":true,"Url":"https://bingeapi.st/embed/movie/tt0137523?download=1"},
              {"Id":"bingeapi","Available":true,"Url":"https://bingeapi.st/embed/movie/550"}
            ]}"""
        }
        val choices = resolver.embeddedSources(displayed)
        assertEquals(listOf("bingeapi","vidora"), choices.map { it.id })
        assertEquals("https://bingeapi.st/embed/movie/tt0137523?download=0&resume=0&servers=85%2C87%2C86%2C96%2C93%2C81%2C88%2C82%2C94%2C92%2C91%2C95%2C84%2C80",
            choices.first().urlAt(320000000).toString())
        assertTrue(!choices.first().failover)
    }

    @Test fun verifiedEpisodeEmbedOnly() = runBlocking {
        val resolver = MegaPlayPlaybackResolver { _, _ ->
            """{"Providers":[
              {"Id":"bingeapi","Available":true,"Url":"https://bingeapi.st/embed/tv/224377/1/2"},
              {"Id":"vidora","Available":true,"Url":"https://vidora.ac.example.org/tv/224377/1/2"}
            ]}"""
        }
        val options = resolver.embeddedSources(displayed)
        assertTrue(!options.first().needsSandbox)
        assertTrue(options.last().needsSandbox)
        assertEquals("0", options.first().url.queryParameter("episodes"))
    }

    private val displayed = "11111111111111111111111111111111"
    private val linked = "22222222222222222222222222222222"

    @Test
    fun requestsTicketForNativeSourceReturnedByMegaPlay() = runBlocking {
        val requests = mutableListOf<Pair<String, String>>()
        val resolver = MegaPlayPlaybackResolver { method, path ->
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
        val resolver = MegaPlayPlaybackResolver { method, path ->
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
        val resolver = MegaPlayPlaybackResolver { method, _ ->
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
        val resolver = MegaPlayPlaybackResolver { method, _ ->
            if (method == "GET") """{"Local":true}"""
            else throw ApiException("sensitive response text", 403)
        }

        assertEquals("MegaPlay ticket request failed (HTTP 403).", failureMessage(resolver))
    }

    @Test
    fun rejectsAnInvalidNativeSourceWithoutRequestingATicket() = runBlocking {
        val resolver = MegaPlayPlaybackResolver { method, _ ->
            assertEquals("GET", method)
            """{"Local":true,"NativeSource":"../../not-an-item"}"""
        }

        assertEquals("MegaPlay returned an invalid native item ID.", failureMessage(resolver))
    }

    @Test
    fun listsAdvertisedAndroidEmbedsInOrderEvenWhenLocalIsFalse() = runBlocking {
        val resolver = MegaPlayPlaybackResolver { method, path ->
            assertEquals("GET", method)
            assertEquals("/MegaPlayWeb/Playback/$displayed", path)
            """
                {
                    "Local": false,
                    "Devices": { "android": ["preferred", "backup"] },
                    "Providers": [
                        {"Id":"backup","Available":true,"Url":"https://second.example/embed"},
                        {"Id":"desktop","Available":true,"Clients":["desktop"],"Url":"https://desktop.example/embed"},
                        {"Id":"insecure","Available":true,"Url":"http://insecure.example/embed"},
                        {"Id":"disabled","Available":false,"Url":"https://disabled.example/embed"},
                        {"Id":"credentials","Available":true,"Url":"https://user:secret@host.example/embed"},
                        {"Id":"preferred","Name":"Preferred","Available":true,"Clients":["android"],"Url":"https://first.example/embed"},
                        {"Id":"viduki","Available":true,"Url":"https://special.example/embed"},
                        {"Id":"self","Available":true,"Url":"https://appassets.androidplatform.net/embed"}
                    ]
                }
            """.trimIndent()
        }

        val sources = resolver.embeddedSources(displayed)
        assertEquals(listOf("preferred", "backup"), sources.map { it.id })
        assertEquals("Preferred", sources.first().name)
        assertEquals("https://first.example/embed", sources.first().url.toString())
    }

    private suspend fun failureMessage(resolver: MegaPlayPlaybackResolver): String? {
        val failure = runCatching { resolver.resolve(displayed) }.exceptionOrNull()
        assertTrue(failure is MegaPlayPlaybackException)
        return failure?.message
    }

    @Test
    fun usesTheProviderResumeParameterWithoutReplacingOtherQueryValues() = runBlocking {
        val resolver = MegaPlayPlaybackResolver { _, _ ->
            """{"Providers":[{"Id":"vidora","Available":true,"Url":"https://first.example/embed?mode=tv&startAt=12"}]}"""
        }
        val source = resolver.embeddedSources(displayed).single()
        assertEquals("https://first.example/embed?mode=tv&startAt=44", source.urlAt(440_000_000L).toString())
        assertEquals("https://first.example/embed?mode=tv&startAt=0", source.urlAt(0L).toString())
    }
}



