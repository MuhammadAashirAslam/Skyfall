package com.skyfall.android.screen

import com.skyfall.android.core.ScreenBounds

/**
 * An actionable element to mark on a screenshot: its 1-based list index and visible display bounds.
 */
data class ScreenMark(
    val index: Int,
    val bounds: ScreenBounds,
)

/**
 * Pure-JVM layout for Set-of-Mark screenshot overlays: outlines each element and places a small
 * numbered tag at the first corner that does not overlap any already-placed tag.
 */
object MarkLayout {
    const val MAX_MARKS = 120

    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(o: Box): Boolean =
            left < o.right && o.left < right && top < o.bottom && o.top < bottom
    }

    class Tag(
        val index: Int,
        val label: String,
        val box: Box,
        val tag: Box,
        val pad: Float,
    )

    /** Tag text size for a [width] x [height] image (about 1/60 of the long edge). */
    fun textSize(width: Int, height: Int): Float =
        (maxOf(width, height) / 60f).coerceIn(11f, 28f)

    /**
     * Computes tag positions for up to [MAX_MARKS] marks.
     * [scale] is image pixels per display pixel; [measure] returns the drawn width of a label.
     */
    fun place(
        marks: List<ScreenMark>,
        scale: Float,
        width: Int,
        height: Int,
        measure: (String) -> Float,
    ): List<Tag> {
        if (width <= 0 || height <= 0 || marks.isEmpty()) return emptyList()

        val capped = if (marks.size > MAX_MARKS) marks.take(MAX_MARKS) else marks
        val size = textSize(width, height)
        val pad = size / 6f
        val tagH = size + 2f * pad
        val maxW = width.toFloat()
        val maxH = height.toFloat()
        val placed = ArrayList<Tag>(capped.size)

        for (mark in capped) {
            val b = mark.bounds
            val box = Box(
                left = (b.left * scale).coerceIn(0f, maxW),
                top = (b.top * scale).coerceIn(0f, maxH),
                right = (b.right * scale).coerceIn(0f, maxW),
                bottom = (b.bottom * scale).coerceIn(0f, maxH),
            )
            if (box.right - box.left < 1f || box.bottom - box.top < 1f) continue

            val label = mark.index.toString()
            val tagW = measure(label) + 2f * pad
            val corners = listOf(
                box.left to box.top,
                box.right - tagW to box.top,
                box.left to box.bottom - tagH,
                box.right - tagW to box.bottom - tagH,
                box.left to box.top - tagH,
            ).map { (x, y) ->
                val l = x.coerceIn(0f, maxOf(0f, maxW - tagW))
                val t = y.coerceIn(0f, maxOf(0f, maxH - tagH))
                Box(l, t, l + tagW, t + tagH)
            }

            val tag = corners.firstOrNull { candidate ->
                placed.none { existing -> existing.tag.overlaps(candidate) }
            } ?: corners.first()

            placed += Tag(
                index = mark.index,
                label = label,
                box = box,
                tag = tag,
                pad = pad,
            )
        }
        return placed
    }
}
