package com.skyfall.android.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.skyfall.android.core.ServiceBridge

/**
 * Skyfall's AccessibilityService bridging screen reading, gesture/input execution,
 * settle detection, hardware volume-down emergency stop, and Compose overlay lifecycle.
 */
class SkyfallAccessibilityService : AccessibilityService() {

    val idleWaiter = IdleWaiter { SystemClock.uptimeMillis() }
    val executor = AccessibilityExecutor(this)

    @Volatile
    private var lastVolumeDownAt: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ServiceBridge.deviceBackend = executor
        ServiceBridge.setAccessibilityConnected(true)
        refreshIgnoredWindows()
        try {
            onServiceOverlayAttach?.invoke(this)
        } catch (t: Throwable) {
            Log.w(TAG, "Overlay attach hook failed", t)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val type = e.eventType
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            refreshIgnoredWindows()
        }
        idleWaiter.onEvent(
            packageName = e.packageName,
            eventType = type,
            windowId = e.windowId,
            className = e.className,
        )
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val e = event ?: return super.onKeyEvent(event)
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            e.action == KeyEvent.ACTION_DOWN &&
            e.repeatCount == 0
        ) {
            val now = SystemClock.uptimeMillis()
            val prev = lastVolumeDownAt
            if (prev != 0L && (now - prev) <= DOUBLE_PRESS_WINDOW_MS) {
                lastVolumeDownAt = 0L
                ServiceBridge.onStopAllRequest?.invoke()
            } else {
                lastVolumeDownAt = now
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    internal fun refreshIgnoredWindows() {
        val ws = try {
            windows
        } catch (_: RuntimeException) {
            return
        }
        val metrics = resources.displayMetrics
        val screenArea = metrics.widthPixels.toLong() * metrics.heightPixels
        val rect = Rect()
        val ignored = HashSet<Int>()

        for (w in ws) {
            val ignore = when (w.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD,
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY,
                AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
                -> true
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    w.getBoundsInScreen(rect)
                    rect.width().toLong() * rect.height() * SMALL_SYSTEM_WINDOW < screenArea
                }
                else -> false
            }
            if (ignore) ignored.add(w.id)
        }
        idleWaiter.ignoredWindows = ignored
    }

    private fun cleanup() {
        try {
            onServiceOverlayDetach?.invoke()
        } catch (t: Throwable) {
            Log.w(TAG, "Overlay detach hook failed", t)
        }
        if (instance === this) {
            instance = null
            if (ServiceBridge.deviceBackend === executor) {
                ServiceBridge.deviceBackend = null
            }
            ServiceBridge.setAccessibilityConnected(false)
        }
    }

    companion object {
        private const val TAG = "SkyfallAccessibility"
        private const val DOUBLE_PRESS_WINDOW_MS = 600L
        private const val SMALL_SYSTEM_WINDOW = 4

        @Volatile
        var instance: SkyfallAccessibilityService? = null
            private set

        @Volatile
        var onServiceOverlayAttach: ((SkyfallAccessibilityService) -> Unit)? = null

        @Volatile
        var onServiceOverlayDetach: (() -> Unit)? = null
    }
}
