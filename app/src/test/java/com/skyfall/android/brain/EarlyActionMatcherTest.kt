package com.skyfall.android.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EarlyActionMatcherTest {

    @Test
    fun matchesUnambiguousSingleWordAppsMidSentence() {
        val linkedin = EarlyActionMatcher.match("open linkedin")
        assertEquals(SkyfallCommand.OpenApp("LinkedIn"), linkedin?.command)
        assertEquals("app:linkedin", linkedin?.targetKey)

        val linkedinLong = EarlyActionMatcher.match("Hey Skyfall open linkedin and click the post button")
        assertEquals(SkyfallCommand.OpenApp("LinkedIn"), linkedinLong?.command)

        val whatsapp = EarlyActionMatcher.match("open whatsapp")
        assertEquals(SkyfallCommand.OpenApp("WhatsApp"), whatsapp?.command)
    }

    @Test
    fun waitsOnAmbiguousPrefixesUntilMultiWordOrContinuation() {
        assertNull(EarlyActionMatcher.match("open google"))
        assertNull(EarlyActionMatcher.match("open"))

        val maps = EarlyActionMatcher.match("open google maps and search coffee")
        assertEquals(SkyfallCommand.OpenApp("Maps"), maps?.command)
        assertEquals("app:maps", maps?.targetKey)
    }

    @Test
    fun matchesUrlsWithContinuationBoundary() {
        val github = EarlyActionMatcher.match("go to github.com and search skyfall")
        assertEquals(SkyfallCommand.OpenUrl("https://github.com"), github?.command)
        assertEquals("url:github.com", github?.targetKey)

        // Incomplete URL without continuation should not jump prematurely
        assertNull(EarlyActionMatcher.match("go to github.co"))
    }

    @Test
    fun ignoresGenericOrMutatingPhrases() {
        assertNull(EarlyActionMatcher.match("open it"))
        assertNull(EarlyActionMatcher.match("open the page"))
        assertNull(EarlyActionMatcher.match("send email to a@b.com"))
        assertNull(EarlyActionMatcher.match("tap post"))
        assertNull(EarlyActionMatcher.match("delete message"))
    }
}
