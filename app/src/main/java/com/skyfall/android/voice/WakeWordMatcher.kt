package com.skyfall.android.voice

import kotlin.math.sqrt

/**
 * Pure-JVM wake-word transcript matcher and RMS energy calculator.
 */
object WakeWordMatcher {

    data class WakeMatch(
        val matchedPhrase: String,
        val trailingCommand: String,
    )

    private val WAKE_REGEX = Regex(
        """\b(hey\s+sky\s*fall|hi\s+sky\s*fall|ok(?:ay)?\s+sky\s*fall|hey\s+skype\s*all|hey\s+sky\s*full|hey\s+sky\s*fell|hey\s+skypal|a\s+sky\s*fall|sky\s*fall)\b(?:[\s,.:;!?-]+(.*))?""",
        RegexOption.IGNORE_CASE,
    )

    fun match(transcript: String): WakeMatch? {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) return null
        val m = WAKE_REGEX.find(trimmed) ?: return null
        val phrase = m.groupValues[1].trim()
        val trailing = m.groupValues[2].trim()
        return WakeMatch(matchedPhrase = phrase, trailingCommand = trailing)
    }

    /**
     * Zero-allocation RMS calculation over [count] PCM16 samples.
     */
    fun computeRms(pcm: ShortArray, count: Int): Double {
        val safeCount = count.coerceIn(0, pcm.size)
        if (safeCount == 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until safeCount) {
            val s = pcm[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / safeCount)
    }
}
