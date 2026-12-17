package com.skyfall.android.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordMatcherTest {

    @Test
    fun matchesHeySkyfallAndTrailingCommand() {
        val bare = WakeWordMatcher.match("Hey Skyfall")
        assertNotNull(bare)
        assertEquals("", bare!!.trailingCommand)

        val split = WakeWordMatcher.match("hey sky fall")
        assertNotNull(split)
        assertEquals("", split!!.trailingCommand)

        val withCmd = WakeWordMatcher.match("Hey Skyfall, open YouTube and search Markiplier")
        assertNotNull(withCmd)
        assertEquals("open YouTube and search Markiplier", withCmd!!.trailingCommand)

        val okVariant = WakeWordMatcher.match("okay skyfall open gmail")
        assertNotNull(okVariant)
        assertEquals("open gmail", okVariant!!.trailingCommand)

        val phoneticFull = WakeWordMatcher.match("hey sky full")
        assertNotNull(phoneticFull)
        assertEquals("", phoneticFull!!.trailingCommand)

        val bareSkyfall = WakeWordMatcher.match("skyfall open youtube")
        assertNotNull(bareSkyfall)
        assertEquals("open youtube", bareSkyfall!!.trailingCommand)
    }

    @Test
    fun ignoresUnrelatedSpeechAndComputesRms() {
        assertNull(WakeWordMatcher.match("hello there how are you"))
        assertNull(WakeWordMatcher.match("open youtube and search markiplier"))

        val silence = ShortArray(1024) { 0 }
        assertEquals(0.0, WakeWordMatcher.computeRms(silence, silence.size), 0.01)

        val speech = ShortArray(1024) { 1200 }
        assertTrue(WakeWordMatcher.computeRms(speech, speech.size) >= 1199.0)
    }
}
