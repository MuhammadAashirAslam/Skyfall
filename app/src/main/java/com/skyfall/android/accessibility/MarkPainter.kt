package com.skyfall.android.accessibility

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.skyfall.android.screen.MarkLayout
import com.skyfall.android.screen.ScreenMark

/**
 * Draws Set-of-Mark outlines and numbered corner tags onto a software screenshot bitmap.
 * Always ensure the returned bitmap is mutable ARGB_8888; never pass an immutable hardware bitmap
 * directly without copying.
 */
object MarkPainter {

    private val COLORS = intArrayOf(
        Color.rgb(230, 25, 75),
        Color.rgb(0, 130, 200),
        Color.rgb(60, 160, 60),
        Color.rgb(245, 130, 48),
        Color.rgb(145, 30, 180),
        Color.rgb(0, 128, 128),
        Color.rgb(170, 110, 40),
        Color.rgb(128, 0, 0),
    )

    /**
     * Paints [marks] onto [bitmap] using [scale] (bitmap pixels per display pixel).
     * Returns [bitmap] if already mutable ARGB_8888, or a mutable ARGB_8888 copy otherwise.
     */
    fun paint(bitmap: Bitmap, marks: List<ScreenMark>, scale: Float): Bitmap {
        val target = if (bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return bitmap
        }
        if (marks.isEmpty()) return target

        val canvas = Canvas(target)
        val textSize = MarkLayout.textSize(target.width, target.height)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            isFakeBoldText = true
        }
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, textSize / 9f)
        }
        val fillPaint = Paint().apply {
            style = Paint.Style.FILL
        }

        val tags = MarkLayout.place(marks, scale, target.width, target.height) { label ->
            textPaint.measureText(label)
        }

        for (tag in tags) {
            outlinePaint.color = COLORS[Math.floorMod(tag.index, COLORS.size)]
            canvas.drawRect(
                RectF(tag.box.left, tag.box.top, tag.box.right, tag.box.bottom),
                outlinePaint,
            )
        }

        // Draw numbered tags after all outlines so no outline crosses a tag label.
        for (tag in tags) {
            fillPaint.color = COLORS[Math.floorMod(tag.index, COLORS.size)]
            canvas.drawRect(
                RectF(tag.tag.left, tag.tag.top, tag.tag.right, tag.tag.bottom),
                fillPaint,
            )
            canvas.drawText(
                tag.label,
                tag.tag.left + tag.pad,
                tag.tag.bottom - tag.pad - textPaint.descent() / 2f,
                textPaint,
            )
        }

        return target
    }
}
