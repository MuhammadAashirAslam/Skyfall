package com.skyfall.android.screen

import com.skyfall.android.core.ScreenBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeCompressorTest {

    @Test
    fun foldsChildTextAndMasksPasswordFields() {
        val childText = UiNode(
            windowId = 1,
            path = listOf(0, 0),
            className = "android.widget.TextView",
            text = "Compose",
            contentDescription = null,
            hint = null,
            viewId = null,
            bounds = ScreenBounds(820, 2020, 980, 2120),
            clickable = false,
        )
        val composeButton = UiNode(
            windowId = 1,
            path = listOf(0),
            className = "android.widget.FrameLayout",
            text = null,
            contentDescription = null,
            hint = null,
            viewId = "compose_btn",
            bounds = ScreenBounds(800, 2000, 1000, 2160),
            clickable = true,
            children = listOf(childText),
        )
        val passwordField = UiNode(
            windowId = 1,
            path = listOf(1),
            className = "android.widget.EditText",
            text = "SuperSecret123",
            contentDescription = null,
            hint = "Password",
            viewId = "pw",
            bounds = ScreenBounds(100, 400, 900, 520),
            clickable = true,
            editable = true,
            password = true,
        )
        val root = UiNode(
            windowId = 1,
            path = emptyList(),
            className = "android.widget.FrameLayout",
            text = null,
            contentDescription = null,
            hint = null,
            viewId = null,
            bounds = ScreenBounds(0, 0, 1080, 2400),
            children = listOf(composeButton, passwordField),
        )

        val snapshot = ScreenSnapshot(
            packageName = "com.google.android.gm",
            displayWidth = 1080,
            displayHeight = 2400,
            roots = listOf(root),
        )
        val compressed = TreeCompressor.compress(snapshot)

        assertTrue(compressed.text.contains("Compose"))
        assertFalse(compressed.text.contains("SuperSecret123"))
        assertTrue(compressed.text.contains("[password]"))

        val obs = compressed.toScreenObservation()
        val found = TreeCompressor.findBestMatch(obs, "compose")
        assertNotNull(found)
        assertEquals(1, found!!.index)
    }
}
