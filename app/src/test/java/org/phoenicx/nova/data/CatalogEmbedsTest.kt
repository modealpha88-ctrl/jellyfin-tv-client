package org.phoenicx.nova.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogEmbedsTest {
    @Test fun movieRequiresNoLibraryUuid() {
        assertEquals(listOf(
            "https://bingeapi.st/embed/movie/550?download=0&resume=0&servers=85%2C87%2C86%2C96%2C93%2C81%2C88%2C82%2C94%2C92%2C91%2C95%2C84%2C80",
            "https://player.videasy.ws/embed/movie/550?autoplay=1&autonext=0",
            "https://www.viduki.net/1/movie/550", "https://vidora.ac/movie/550",
            "https://vidspark.to/movie/550", "https://vidsrc.to/embed/movie/550"
        ), CatalogEmbeds.sources("movie", "550", 1, 1).map { it.url.toString() })
    }

    @Test fun episodePreservesSelection() {
        val sources = CatalogEmbeds.sources("tv", "1399", 2, 3)
        assertEquals(6, sources.size)
        assertEquals("videasy", sources[1].id)
        val easy = sources[1]
        assertTrue(easy.copy(url = easy.url.newBuilder().host("player.videasy.ws.example.org").build()).needsSandbox)
        assertTrue(easy.copy(url = easy.url.newBuilder().encodedPath("/unknown").build()).needsSandbox)
        assertTrue(easy.copy(id = "provider-custom").needsSandbox)
        assertEquals("90", sources[1].urlAt(900000000).queryParameter("startAt"))
        assertEquals(listOf("85,87,86,96,93,81,88,82,94,92,91,95,84,80"), sources.first().url.queryParameterValues("servers"))
        assertEquals("bingeapi", sources.first().id)
        assertEquals("0", sources.first().url.queryParameter("autonext"))
        assertEquals(listOf("bingeapi", "videasy", "vidora"), sources.filterNot { it.needsSandbox }.map { it.id })
        assertEquals("/embed/tv/tt0903747/1/2", CatalogEmbeds.sources("tv", "tt0903747", 1, 2).first().url.encodedPath)
        assertTrue(sources.all { it.url.encodedPath.endsWith("/tv/1399/2/3") })
    }

    @Test fun imdbOmitsTmdbOnlyProvider() {
        assertEquals(listOf("bingeapi", "videasy", "viduki", "vidspark", "vidsrc"),
            CatalogEmbeds.sources("movie", "tt0137523", 1, 1).map { it.id })
    }

    @Test fun rejectsInvalidRequests() {
        for (id in listOf("", "0", "1?x", "../evil", "tt123", "12345678901234567890123456789012")) {
            assertTrue(CatalogEmbeds.sources("movie", id, 1, 1).isEmpty())
        }
        assertTrue(CatalogEmbeds.sources("tv", "1", 0, 1).isEmpty())
        assertTrue(CatalogEmbeds.sources("tv", "1", 1, 0).isEmpty())
        assertTrue(CatalogEmbeds.sources("anime", "1", 1, 1).isEmpty())
    }
}
