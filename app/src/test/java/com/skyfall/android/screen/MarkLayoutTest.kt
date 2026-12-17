package com.skyfall.android.screen

import com.skyfall.android.core.ScreenBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkLayoutTest {

    @Test
    fun placesNonOverlappingCornerTagsAndScalesCoordinates() {
        val marks = listOf(
            ScreenMark(1, ScreenBounds(100, 100, 300, 200)),
            ScreenMark(2, ScreenBounds(100, 100, 300, 200)),
            ScreenMark(3, ScreenBounds(400, 500, 600, 620)),
        )
        val tags = MarkLayout.place(
            marks = marks,
            scale = 0.5f,
            width = 540,
            height = 1200,
            measure = { it.length * 14f },
        )

        assertEquals(3, tags.size)
        // First mark should be scaled by 0.5f
        assertEquals(50f, tags[0].box.left, 0.01f)
        assertEquals(50f, tags[0].box.top, 0.01f)
        assertEquals(150f, tags[0].box.right, 0.01f)
        assertEquals(100f, tags[0].box.bottom, 0.01f)

        // Second mark shares exact bounds, so its corner tag must move to avoid overlapping tag 1
        assertFalse(tags[0].tag.overlaps(tags[1].tag))
    }

    @Test
    fun enforcesMaxMarksCap() {
        val marks = (1..200).map { idx ->
            ScreenMark(idx, ScreenBounds(10, idx * 10, 100, idx * 10 + 8))
        }
        val tags = MarkLayout.place(
            marks = marks,
            scale = 1f,
            width = 1080,
            height = 2400,
            measure = { it.length * 10f },
        )
        assertEquals(MarkLayout.MAX_MARKS, tags.size)
        assertTrue(tags.last().index == MarkLayout.MAX_MARKS)
    }
}
