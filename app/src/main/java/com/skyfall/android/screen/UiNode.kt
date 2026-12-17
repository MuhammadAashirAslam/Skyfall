package com.skyfall.android.screen

import com.skyfall.android.core.ScreenBounds

/**
 * Pure-JVM representation of a single node in the Android accessibility tree.
 */
data class UiNode(
    val windowId: Int,
    val path: List<Int>,
    val className: String?,
    val text: String?,
    val contentDescription: String?,
    val hint: String?,
    val viewId: String?,
    val bounds: ScreenBounds,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val selected: Boolean = false,
    val password: Boolean = false,
    val moreAfter: Boolean = false,
    val moreBefore: Boolean = false,
    val horizontal: Boolean = false,
    val visibleToUser: Boolean = true,
    val hasRange: Boolean = false,
    val uncovered: ScreenBounds? = null,
    val covered: Boolean = false,
    val children: List<UiNode> = emptyList(),
) {
    val isActionable: Boolean
        get() = clickable || longClickable || editable || scrollable || checkable
}

/**
 * Pure-JVM snapshot of all visible accessibility windows on screen.
 */
data class ScreenSnapshot(
    val packageName: String?,
    val displayWidth: Int,
    val displayHeight: Int,
    val roots: List<UiNode>,
    val keyboardVisible: Boolean = false,
    val density: Float = DEFAULT_DENSITY,
    val systemWindowIds: Set<Int> = emptySet(),
    val ownAppInFront: Boolean = false,
    val activeIsSystem: Boolean = false,
    val truncated: Boolean = false,
) {
    val appRoots: List<UiNode>
        get() = roots.filter { it.windowId !in systemWindowIds }

    companion object {
        const val DEFAULT_DENSITY = 2.75f
    }
}

internal fun ScreenBounds.clippedToDisplay(width: Int, height: Int): ScreenBounds {
    val clipped = ScreenBounds(
        left = maxOf(left, 0),
        top = maxOf(top, 0),
        right = minOf(right, width),
        bottom = minOf(bottom, height),
    )
    return if (clipped.isEmpty) this else clipped
}

internal fun ScreenBounds.intersects(other: ScreenBounds): Boolean =
    !isEmpty && !other.isEmpty &&
        left < other.right && other.left < right &&
        top < other.bottom && other.top < bottom

internal fun ScreenBounds.contains(other: ScreenBounds): Boolean =
    left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

internal fun ScreenBounds.containsPoint(x: Int, y: Int): Boolean =
    x in left until right && y in top until bottom
