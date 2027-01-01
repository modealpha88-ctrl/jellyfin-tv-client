package org.phoenicx.nova.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogEmbedsTest {
    @Test fun movieRequiresNoLibraryUuid() {
        assertEquals(listOf(
            "https://bingeapi.st/embed/movie/550?download=0&resume=0&servers=87",
            "https://www.viduki.net/1/movie/550", "https://vidora.ac/movie/550",
            "https://vidspark.to/movie/550", "https://vidsrc.to/embed/movie/550"
        ), CatalogEmbeds.sources("movie", "550", 1, 1).map { it.url.toString() })
    }

    @Test fun episodePreservesSelection() {
        val sources = CatalogEmbeds.sources("tv", "1399", 2, 3)
        assertEquals(5, sources.size)
        assertEquals(listOf("87"), sources.first().url.queryParameterValues("servers"))
        assertEquals("bingeapi", sources.first().id)
        assertEquals("0", sources.first().url.queryParameter("autonext"))
        assertEquals(listOf("bingeapi", "vidora"), sources.filterNot { it.needsSandbox }.map { it.id })
        assertEquals("/embed/tv/tt0903747/1/2", CatalogEmbeds.sources("tv", "tt0903747", 1, 2).first().url.encodedPath)
        assertTrue(sources.all { it.url.encodedPath.endsWith("/tv/1399/2/3") })
    }

    @Test fun imdbOmitsTmdbOnlyProvider() {
        assertEquals(listOf("bingeapi", "viduki", "vidspark", "vidsrc"),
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
