package org.phoenicx.nova.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleMatcherTest {
    @Test fun misspellingsAndSwappedLetters() {
        val samples = mapOf(
            "interstellr" to "Interstellar",
            "harry pottter" to "Harry Potter and the Sorcerer's Stone",
            "nartuo" to "Naruto",
            "spidr man" to "Spider-Man: No Way Home",
            "the maritan" to "The Martian",
        )
        samples.forEach { (typed, title) ->
            assertEquals(title, TitleMatcher.suggest(typed, listOf("Blade Runner", title, "The Matrix")).first().title)
        }
    }

    @Test fun punctuationAndCaseAreIgnored() {
        assertTrue(TitleMatcher.isDirectMatch("SPIDER MAN", "Spider-Man: No Way Home"))
        assertTrue(TitleMatcher.isDirectMatch("Queens Gambit", "Queen's Gambit"))
        assertFalse(TitleMatcher.isDirectMatch("nartuo", "Naruto"))
    }

    @Test fun noUnrelatedOrTinyQueriesAndNoExactCorrection() {
        assertTrue(TitleMatcher.suggest("zzzzz", listOf("Naruto", "Interstellar")).isEmpty())
        assertTrue(TitleMatcher.suggest("na", listOf("Naruto")).isEmpty())
        assertTrue(TitleMatcher.suggest("Naruto", listOf("Naruto")).isEmpty())
    }
}
