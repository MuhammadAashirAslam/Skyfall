package com.skyfall.android.brain

import com.skyfall.android.core.ElementSummary
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantRouterTest {

    @Test
    fun routesYouTubeSearchToDeepLink() {
        val plan = InstantRouter.route("Open YouTube and search Markiplier")
        assertNotNull(plan)
        assertFalse(plan!!.continueWithLlm)
        assertEquals(1, plan.commands.size)
        val cmd = plan.commands.first() as SkyfallCommand.OpenUrl
        assertTrue(cmd.url.startsWith("https://www.youtube.com/results?search_query="))
        assertTrue(cmd.url.contains("Markiplier"))
    }

    @Test
    fun routesGoogleSearchToDeepLink() {
        val plan = InstantRouter.route("Go to google.com and search AI news")
        assertNotNull(plan)
        assertFalse(plan!!.continueWithLlm)
        val cmd = plan.commands.first() as SkyfallCommand.OpenUrl
        assertTrue(cmd.url.startsWith("https://www.google.com/search?q="))
        assertTrue(cmd.url.contains("AI+news"))
    }

    @Test
    fun routesEmailDraftAndSetsContinueWithLlmWhenClickSendRequested() {
        val plan = InstantRouter.route(
            "Open Gmail, write an email to alex@example.com that are you coming to the meeting tonight, and click send"
        )
        assertNotNull(plan)
        assertTrue(plan!!.continueWithLlm)
        val cmd = plan.commands.first() as SkyfallCommand.ComposeEmail
        assertEquals("alex@example.com", cmd.to)
        assertTrue(cmd.body.contains("meeting tonight"))
    }

    @Test
    fun routesEmailDraftWithoutSendingWhenNotAskedToSend() {
        val plan = InstantRouter.route("Write an email to john@example.com saying see you at 5")
        assertNotNull(plan)
        assertFalse(plan!!.continueWithLlm)
        val cmd = plan.commands.first() as SkyfallCommand.ComposeEmail
        assertEquals("john@example.com", cmd.to)
        assertTrue(cmd.body.contains("see you at 5"))
    }

    @Test
    fun routesWhatsAppInAppSearch() {
        val plan = InstantRouter.route("Open WhatsApp and search Sarah")
        assertNotNull(plan)
        assertFalse(plan!!.continueWithLlm)
        assertEquals(2, plan.commands.size)
        assertEquals(SkyfallCommand.OpenApp("WhatsApp"), plan.commands[0])
        assertEquals(SkyfallCommand.SearchInApp("Sarah"), plan.commands[1])
    }

    @Test
    fun routesDirectAppLaunchAndFallsBackOnComplexTask() {
        val simple = InstantRouter.route("Open Gmail")
        assertNotNull(simple)
        assertEquals(SkyfallCommand.OpenApp("Gmail"), simple!!.commands.first())

        val complex = InstantRouter.route("Open Gmail and find my flight confirmation from Delta")
        assertNull(complex)
    }

    @Test
    fun routesDirectScreenTapFromObservation() {
        val obs = ScreenObservation(
            text = "[1] Button \"Compose\" clickable (900,2100)",
            packageName = "com.google.android.gm",
            displayWidth = 1080,
            displayHeight = 2400,
            elementCount = 1,
            elementsByIndex = mapOf(
                1 to ElementSummary(
                    index = 1,
                    label = "Compose",
                    fullLabel = "Compose",
                    className = "Button",
                    bounds = ScreenBounds(800, 2000, 1000, 2200),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    password = false,
                )
            ),
        )
        val plan = InstantRouter.route("tap Compose", obs)
        assertNotNull(plan)
        assertEquals(SkyfallCommand.TapIndex(1), plan!!.commands.first())
    }
}
