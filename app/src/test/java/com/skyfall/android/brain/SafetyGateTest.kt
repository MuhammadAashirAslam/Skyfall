package com.skyfall.android.brain

import com.skyfall.android.core.ElementSummary
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {

    private fun observationWith(index: Int, label: String, password: Boolean = false): ScreenObservation {
        return ScreenObservation(
            text = "[$index] Button \"$label\"",
            packageName = "com.test.app",
            displayWidth = 1080,
            displayHeight = 2400,
            elementCount = 1,
            elementsByIndex = mapOf(
                index to ElementSummary(
                    index = index,
                    label = label,
                    fullLabel = label,
                    className = "Button",
                    bounds = ScreenBounds(100, 100, 300, 200),
                    clickable = true,
                    editable = !password,
                    scrollable = false,
                    password = password,
                )
            ),
        )
    }

    @Test
    fun confirmsPayDeleteAndSendByDefault() {
        val payObs = observationWith(1, "Pay $19.99")
        assertTrue(
            SafetyGate.evaluate(SkyfallCommand.TapIndex(1), payObs, "buy item", autoConfirmSend = false)
                is SafetyGate.SafetyDecision.Confirm
        )

        val delObs = observationWith(2, "Delete account")
        assertTrue(
            SafetyGate.evaluate(SkyfallCommand.TapIndex(2), delObs, "clean up", autoConfirmSend = false)
                is SafetyGate.SafetyDecision.Confirm
        )

        val sendObs = observationWith(3, "Send")
        assertTrue(
            SafetyGate.evaluate(SkyfallCommand.TapIndex(3), sendObs, "send email", autoConfirmSend = false)
                is SafetyGate.SafetyDecision.Confirm
        )
    }

    @Test
    fun allowsExplicitSendWhenAutoConfirmSendEnabled() {
        val sendObs = observationWith(3, "Send")
        assertTrue(
            SafetyGate.evaluate(
                SkyfallCommand.TapIndex(3),
                sendObs,
                "open gmail and click send",
                autoConfirmSend = true,
            ) is SafetyGate.SafetyDecision.Allow
        )
    }

    @Test
    fun handsPasswordFieldToUser() {
        val passObs = observationWith(4, "Password", password = true)
        assertTrue(
            SafetyGate.evaluate(
                SkyfallCommand.TypeText(4, "secret"),
                passObs,
                "log me in",
                autoConfirmSend = true,
            ) is SafetyGate.SafetyDecision.HandToUser
        )
    }

    @Test
    fun allowsSafeSearchTapAndGuideHighlight() {
        val searchObs = observationWith(5, "Search")
        assertTrue(
            SafetyGate.evaluate(SkyfallCommand.TapIndex(5), searchObs, "search", autoConfirmSend = false)
                is SafetyGate.SafetyDecision.Allow
        )
        assertTrue(
            SafetyGate.evaluate(
                SkyfallCommand.GuideHighlight(5, null, null, "Tap here"),
                searchObs,
                "how do I search",
                autoConfirmSend = false,
            ) is SafetyGate.SafetyDecision.Allow
        )
    }
}
