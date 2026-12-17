package com.skyfall.android.brain

import com.skyfall.android.core.ElementSummary
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import java.text.Normalizer

object SafetyGate {

    sealed class SafetyDecision {
        data object Allow : SafetyDecision()
        data class Confirm(
            val reason: String,
            val targetLabel: String,
            val targetBounds: ScreenBounds?,
        ) : SafetyDecision()

        data class HandToUser(
            val reason: String,
            val targetBounds: ScreenBounds?,
        ) : SafetyDecision()
    }

    private val NON_SEND_RISKY_WORDS = listOf(
        "place order",
        "pay",
        "buy",
        "purchase",
        "checkout",
        "order",
        "transfer",
        "delete",
        "remove",
        "uninstall",
        "erase",
        "reset",
        "post",
        "publish",
        "submit",
        "confirm",
    )

    private val SEND_REGEX = Regex("""\bsend(?:\s+now|\s+it|\s+message|\s+email)?\b""", RegexOption.IGNORE_CASE)
    private val USER_EXPLICIT_SEND = Regex("""\bsend\b""", RegexOption.IGNORE_CASE)

    private val NON_SEND_RISKY_REGEX = Regex(
        """\b(?:${NON_SEND_RISKY_WORDS.joinToString("|") { Regex.escape(it) }})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val INVISIBLE_CHARS = Regex("""[\u00AD\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF]""")

    fun evaluate(
        cmd: SkyfallCommand,
        observation: ScreenObservation?,
        userPrompt: String,
        autoConfirmSend: Boolean,
    ): SafetyDecision {
        // Guide mode never mutates device state.
        if (cmd is SkyfallCommand.GuideHighlight ||
            cmd is SkyfallCommand.Heard ||
            cmd is SkyfallCommand.Say ||
            cmd is SkyfallCommand.WaitMs ||
            cmd is SkyfallCommand.Done
        ) {
            return SafetyDecision.Allow
        }

        if (cmd is SkyfallCommand.TypeText) {
            val targetEl = if (cmd.index != null) observation?.elementsByIndex?.get(cmd.index) else null
            if (targetEl?.password == true) {
                return SafetyDecision.HandToUser(
                    reason = "Password field requires manual entry",
                    targetBounds = targetEl.bounds,
                )
            }
            return SafetyDecision.Allow
        }

        val targetElement: ElementSummary? = when (cmd) {
            is SkyfallCommand.TapIndex -> observation?.elementsByIndex?.get(cmd.index)
            is SkyfallCommand.TapCoord -> observation?.let {
                TreeCompressor.findElementAtNormalized(it, cmd.x, cmd.y)
            }
            else -> null
        }

        if (targetElement != null) {
            if (targetElement.password) {
                return SafetyDecision.HandToUser(
                    reason = "Password field requires manual input",
                    targetBounds = targetElement.bounds,
                )
            }
            val displayLabel = targetElement.label.ifBlank { targetElement.fullLabel }.trim()
            val candidateTexts = listOf(targetElement.label, targetElement.fullLabel)
                .map(::normalizeForCheck)
                .filter { it.isNotEmpty() }

            val matchedNonSend = candidateTexts.firstNotNullOfOrNull { NON_SEND_RISKY_REGEX.find(it)?.value }
            val matchedSend = candidateTexts.any { SEND_REGEX.containsMatchIn(it) }

            if (matchedNonSend != null) {
                return SafetyDecision.Confirm(
                    reason = "Confirm \"$displayLabel\" ($matchedNonSend)",
                    targetLabel = displayLabel,
                    targetBounds = targetElement.bounds,
                )
            }
            if (matchedSend) {
                val userAskedToSend = USER_EXPLICIT_SEND.containsMatchIn(userPrompt)
                return if (autoConfirmSend && userAskedToSend) {
                    SafetyDecision.Allow
                } else {
                    SafetyDecision.Confirm(
                        reason = "Confirm before sending (${displayLabel.ifEmpty { "Send" }})",
                        targetLabel = displayLabel.ifEmpty { "Send" },
                        targetBounds = targetElement.bounds,
                    )
                }
            }
        }

        return SafetyDecision.Allow
    }

    private fun normalizeForCheck(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val stripped = INVISIBLE_CHARS.replace(nfkc, "")
        return stripped.lowercase().trim()
    }
}
