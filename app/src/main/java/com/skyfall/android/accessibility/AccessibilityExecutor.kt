package com.skyfall.android.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import com.skyfall.android.core.ActionResult
import com.skyfall.android.core.DeviceControlBackend
import com.skyfall.android.core.ElementSummary
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.screen.CompressedScreen
import com.skyfall.android.screen.MarkLayout
import com.skyfall.android.screen.ScreenMark
import com.skyfall.android.screen.ScreenSnapshot
import com.skyfall.android.screen.TreeCompressor
import com.skyfall.android.screen.UiNode
import com.skyfall.android.screen.clippedToDisplay
import com.skyfall.android.screen.containsPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Implements [DeviceControlBackend] on top of [SkyfallAccessibilityService].
 */
class AccessibilityExecutor(
    private val serviceProvider: () -> SkyfallAccessibilityService? = { SkyfallAccessibilityService.instance },
) : DeviceControlBackend {

    constructor(service: SkyfallAccessibilityService) : this({ SkyfallAccessibilityService.instance ?: service })

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastSnapshot: ScreenSnapshot? = null

    @Volatile
    private var lastCompressed: com.skyfall.android.screen.CompressedScreen? = null

    private fun requireService(): SkyfallAccessibilityService? = serviceProvider()

    private fun displayBounds(service: SkyfallAccessibilityService): Rect =
        (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds

    override suspend fun readScreen(includeScreenshot: Boolean): ScreenObservation {
        val service = requireService() ?: return ScreenObservation(
            text = "Accessibility service not connected",
            packageName = null,
            displayWidth = 0,
            displayHeight = 0,
            elementCount = 0,
            elementsByIndex = emptyMap(),
        )

        val snapshot = withContext(Dispatchers.IO) {
            captureSnapshot(service, deadline = SystemClock.uptimeMillis() + READ_BUDGET_MS)
        }
        lastSnapshot = snapshot
        val compressed = TreeCompressor.compress(snapshot)
        lastCompressed = compressed

        if (!includeScreenshot) {
            return compressed.toScreenObservation()
        }

        val (jpegBase64, blocked) = captureScreenshotBase64(service, compressed)
        return compressed.toScreenObservation(
            screenshotJpegBase64 = jpegBase64,
            captureBlocked = blocked,
        )
    }

    override suspend fun readScreenHash(): Int {
        val service = requireService() ?: return 0
        val snapshot = withContext(Dispatchers.IO) {
            captureSnapshot(service, deadline = SystemClock.uptimeMillis() + READ_BUDGET_MS)
        }
        return TreeCompressor.stabilityHash(snapshot)
    }

    override suspend fun waitForSettle(waitForChange: Boolean, timeoutMs: Long) {
        val service = requireService() ?: return
        val capped = timeoutMs.coerceAtLeast(1L)
        val policy = SettlePolicy(
            firstEventMs = minOf(320L, capped),
            quietMs = 95L,
            capMs = capped,
            stableGapMs = 80L,
        )
        val baseline = lastSnapshot?.let { TreeCompressor.stabilityHash(it) }
        service.idleWaiter.settle(
            policy = policy,
            waitForChange = waitForChange,
            baseline = baseline,
            sample = { deadline ->
                val snap = withContext(Dispatchers.IO) { captureSnapshot(service, deadline = deadline) }
                ScreenSample(
                    hash = if (snap.truncated) 0 else TreeCompressor.stabilityHash(snap),
                    busy = TreeCompressor.isBusy(snap),
                    truncated = snap.truncated,
                )
            },
        )
    }

    override suspend fun tapIndex(index: Int, observation: ScreenObservation): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")
        val element = observation.elementsByIndex[index]
            ?: return ActionResult(ok = false, message = "Element [$index] not found")

        val liveNode = resolveElementNode(service, index, element)
        val targetBounds = liveNode?.let { boundsOf(it) }?.takeIf { !it.isEmpty } ?: element.bounds
        val display = displayBounds(service)
        val clipped = targetBounds.clippedToDisplay(display.width(), display.height())

        // Prefer Accessibility ACTION_CLICK on native View controls (especially bottom-bar items near
        // the system gesture strip); fall back to gesture tap for WebViews / custom Compose pointers.
        if (liveNode != null && performClickAction(liveNode)) {
            return ActionResult(
                ok = true,
                message = "Clicked [$index] \"${element.label}\"",
                targetBounds = clipped,
            )
        }

        if (!clipped.isEmpty) {
            var gestured = dispatchTapGesture(service, clipped.centerX, clipped.centerY)
            if (!gestured) {
                delay(180L)
                gestured = dispatchTapGesture(service, clipped.centerX, clipped.centerY)
            }
            if (gestured) {
                return ActionResult(
                    ok = true,
                    message = "Tapped [$index] \"${element.label}\"",
                    targetBounds = clipped,
                )
            }
        }

        return ActionResult(
            ok = false,
            message = "Failed to tap [$index] \"${element.label}\"",
            targetBounds = clipped,
        )
    }

    override suspend fun tapPoint(x: Int, y: Int): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")
        val display = displayBounds(service)
        val clampedX = if (display.width() > 0) x.coerceIn(0, display.width() - 1) else x
        val clampedY = if (display.height() > 0) y.coerceIn(0, display.height() - 1) else y
        val ok = dispatchTapGesture(service, clampedX, clampedY) || run {
            delay(180L)
            dispatchTapGesture(service, clampedX, clampedY)
        }
        val bounds = ScreenBounds(clampedX, clampedY, clampedX, clampedY)
        return ActionResult(
            ok = ok,
            message = if (ok) "Tapped ($clampedX, $clampedY)" else "Tap failed at ($clampedX, $clampedY)",
            targetBounds = bounds,
        )
    }

    override suspend fun typeText(index: Int?, text: String, observation: ScreenObservation): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        var targetNode: AccessibilityNodeInfo? = null
        var targetBounds: ScreenBounds? = null

        if (index != null) {
            val element = observation.elementsByIndex[index]
                ?: return ActionResult(ok = false, message = "Element [$index] not found")
            targetBounds = element.bounds
            val resolved = resolveElementNode(service, index, element)
            if (resolved != null && resolved.isEditable) {
                resolved.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                targetNode = resolved
            } else {
                // Tap the target first to activate / focus the underlying input field
                val display = displayBounds(service)
                val clipped = element.bounds.clippedToDisplay(display.width(), display.height())
                dispatchTapGesture(service, clipped.centerX, clipped.centerY)
                delay(200L)
                targetNode = findFocusedEditableNode(service)
                    ?: resolveElementNode(service, index, element)?.takeIf { it.isEditable }
            }
        } else {
            targetNode = findFocusedEditableNode(service)
        }

        if (targetNode == null) {
            return ActionResult(
                ok = false,
                message = "No editable input field focused",
                targetBounds = targetBounds,
            )
        }

        val liveBounds = boundsOf(targetNode).takeIf { !it.isEmpty } ?: targetBounds
        val setTextArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)) {
            return ActionResult(
                ok = true,
                message = "Typed text into input",
                targetBounds = liveBounds,
            )
        }

        // Fallback: ClipboardManager + ACTION_PASTE
        val pasted = withContext(Dispatchers.Main.immediate) {
            val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@withContext false
            cm.setPrimaryClip(ClipData.newPlainText("skyfall_input", text))
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }

        return ActionResult(
            ok = pasted,
            message = if (pasted) "Pasted text into input" else "Failed to set text on input",
            targetBounds = liveBounds,
        )
    }

    override suspend fun pressEnter(): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        val focused = findFocusedEditableNode(service)
        if (focused != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (focused.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) {
                return ActionResult(ok = true, message = "Pressed IME enter")
            }
        }

        // Fallback 1: look for send / search / go / done / enter key on the active IME window
        val imeActionButton = findImeSubmitNode(service)
        if (imeActionButton != null) {
            val b = boundsOf(imeActionButton)
            val clicked = (!b.isEmpty && dispatchTapGesture(service, b.centerX, b.centerY)) ||
                imeActionButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                return ActionResult(ok = true, message = "Tapped keyboard submit button", targetBounds = b)
            }
        }

        // Fallback 2: look for an in-app Send / Search / Go button near the focused field
        val inAppButton = findInAppSubmitNode(service)
        if (inAppButton != null) {
            val b = boundsOf(inAppButton)
            val clicked = (!b.isEmpty && dispatchTapGesture(service, b.centerX, b.centerY)) ||
                inAppButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                return ActionResult(ok = true, message = "Tapped submit button", targetBounds = b)
            }
        }

        return ActionResult(ok = false, message = "Unable to submit via enter or keyboard button")
    }

    override suspend fun scroll(direction: String): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        val dir = direction.trim().lowercase()
        val display = displayBounds(service)
        val w = display.width()
        val h = display.height()
        if (w <= 0 || h <= 0) {
            return ActionResult(ok = false, message = "Invalid display dimensions")
        }

        val cx = w / 2
        val cy = h / 2
        val leftX = (w * 0.25f).toInt()
        val rightX = (w * 0.75f).toInt()
        val topY = (h * 0.25f).toInt()
        val bottomY = (h * 0.75f).toInt()

        val (x1, y1, x2, y2) = when (dir) {
            "down" -> listOf(cx, bottomY, cx, topY)
            "up" -> listOf(cx, topY, cx, bottomY)
            "right" -> listOf(rightX, cy, leftX, cy)
            "left" -> listOf(leftX, cy, rightX, cy)
            else -> return ActionResult(ok = false, message = "Unsupported scroll direction: $direction")
        }

        val ok = dispatchSwipeGesture(service, x1, y1, x2, y2, SCROLL_DURATION_MS)
        return ActionResult(
            ok = ok,
            message = if (ok) "Scrolled $dir" else "Scroll $dir failed",
        )
    }

    override suspend fun globalAction(action: String): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        val code = when (action.trim().lowercase()) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quick settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> return ActionResult(ok = false, message = "Unknown global action: $action")
        }

        val ok = service.performGlobalAction(code)
        return ActionResult(
            ok = ok,
            message = if (ok) "Performed global action: $action" else "Global action failed: $action",
        )
    }

    override suspend fun openApp(name: String): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        val pkg = AppLauncher.resolvePackage(service, name)
            ?: return ActionResult(ok = false, message = "App not found: $name")
        val intent = service.packageManager.getLaunchIntentForPackage(pkg)
            ?: return ActionResult(ok = false, message = "No launch intent for $pkg")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return try {
            service.startActivity(intent)
            ActionResult(ok = true, message = "Opened $name ($pkg)")
        } catch (e: Exception) {
            ActionResult(ok = false, message = "Failed to open $name: ${e.message}")
        }
    }

    override suspend fun openUrl(url: String): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        val normalizedUrl = url.trim().let { raw ->
            if (raw.contains("://")) raw else "https://$raw"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalizedUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            service.startActivity(intent)
            ActionResult(ok = true, message = "Opened URL $normalizedUrl")
        } catch (e: Exception) {
            ActionResult(ok = false, message = "Failed to open URL $normalizedUrl: ${e.message}")
        }
    }

    override suspend fun composeEmail(to: String, subject: String, body: String): ActionResult {
        val service = requireService()
            ?: return ActionResult(ok = false, message = "Accessibility service not connected")

        val mailtoUri = buildString {
            append("mailto:")
            append(Uri.encode(to.trim()))
            val params = ArrayList<String>(2)
            if (subject.isNotBlank()) params.add("subject=${Uri.encode(subject)}")
            if (body.isNotBlank()) params.add("body=${Uri.encode(body)}")
            if (params.isNotEmpty()) {
                append('?')
                append(params.joinToString("&"))
            }
        }

        val baseIntent = Intent(Intent.ACTION_SENDTO, Uri.parse(mailtoUri)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (to.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(to.trim()))
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
        }

        // Prefer Gmail if installed and able to handle the intent
        val gmailIntent = Intent(baseIntent).apply { setPackage(GMAIL_PACKAGE) }
        val gmailAvailable = runCatching {
            service.packageManager.resolveActivity(gmailIntent, 0) != null
        }.getOrDefault(false)

        if (gmailAvailable) {
            try {
                service.startActivity(gmailIntent)
                return ActionResult(ok = true, message = "Opened Gmail compose to $to")
            } catch (_: ActivityNotFoundException) {
                // Fall through to default mail client / chooser
            } catch (_: SecurityException) {
                // Fall through
            }
        }

        return try {
            service.startActivity(baseIntent)
            ActionResult(ok = true, message = "Opened email compose to $to")
        } catch (_: ActivityNotFoundException) {
            try {
                val chooser = Intent.createChooser(baseIntent, "Send email").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                service.startActivity(chooser)
                ActionResult(ok = true, message = "Opened email chooser for $to")
            } catch (e: Exception) {
                ActionResult(ok = false, message = "No email app available: ${e.message}")
            }
        } catch (e: Exception) {
            ActionResult(ok = false, message = "Failed to compose email: ${e.message}")
        }
    }

    override suspend fun findAndSearchInApp(query: String): ActionResult {
        // Wait for the target app window + search bar to actually render after OpenApp.
        var initialObs = readScreen(includeScreenshot = false)
        var searchElement = TreeCompressor.findSearchBar(initialObs)
        val deadline = SystemClock.uptimeMillis() + 2400L
        while (SystemClock.uptimeMillis() < deadline) {
            val inOwnApp = initialObs.packageName == IdleWaiter.OWN_PACKAGE || initialObs.packageName.isNullOrBlank()
            if (!inOwnApp && searchElement != null) break
            delay(140L)
            initialObs = readScreen(includeScreenshot = false)
            searchElement = TreeCompressor.findSearchBar(initialObs)
        }

        if (searchElement == null) {
            return ActionResult(ok = false, message = "No search bar or search button found on screen")
        }

        var activeObs: ScreenObservation = initialObs
        var inputElement: ElementSummary? = searchElement
        if (!searchElement.editable) {
            val tapRes = tapIndex(searchElement.index, initialObs)
            if (!tapRes.ok) return tapRes

            val inputDeadline = SystemClock.uptimeMillis() + 900L
            inputElement = null
            while (SystemClock.uptimeMillis() < inputDeadline) {
                delay(140L)
                activeObs = readScreen(includeScreenshot = false)
                val refreshed = TreeCompressor.findSearchBar(activeObs)
                inputElement = when {
                    refreshed != null && refreshed.editable -> refreshed
                    else -> activeObs.elementsByIndex.values
                        .filter { it.editable }
                        .minByOrNull { it.bounds.centerY }
                }
                if (inputElement != null) break
            }
        }

        val typeRes = typeText(inputElement?.index, query, activeObs)
        if (!typeRes.ok) return typeRes

        delay(150L)
        val enterRes = pressEnter()
        return ActionResult(
            ok = enterRes.ok,
            message = if (enterRes.ok) "Searched for \"$query\"" else "Typed \"$query\" but submit failed: ${enterRes.message}",
            targetBounds = inputElement?.bounds ?: searchElement.bounds,
        )
    }

    // --- Screenshot capture ---

    private suspend fun captureScreenshotBase64(
        service: SkyfallAccessibilityService,
        compressed: CompressedScreen,
    ): Pair<String?, Boolean> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null to true
        }
        return try {
            withContext(Dispatchers.Main.immediate) {
                ServiceBridge.overlayHooks?.setCaptureHidden(true)
            }
            delay(CAPTURE_HIDE_DELAY_MS)
            val result = takeScreenshotWithRetry(service)
            if (result == null) {
                null to true
            } else {
                val base64 = withContext(Dispatchers.Default) {
                    encodeBitmapToBase64(result, compressed)
                }
                if (base64 != null) base64 to false else null to true
            }
        } catch (_: Throwable) {
            null to true
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                ServiceBridge.overlayHooks?.setCaptureHidden(false)
            }
        }
    }

    private suspend fun takeScreenshotWithRetry(service: SkyfallAccessibilityService): Bitmap? {
        val first = takeScreenshotOnce(service)
        if (first is ShotAttempt.Ok) return first.bitmap
        if (first is ShotAttempt.Error && first.code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(350L)
            val second = takeScreenshotOnce(service)
            if (second is ShotAttempt.Ok) return second.bitmap
        }
        return null
    }

    private sealed interface ShotAttempt {
        class Ok(val bitmap: Bitmap) : ShotAttempt
        class Error(val code: Int) : ShotAttempt
    }

    private suspend fun takeScreenshotOnce(service: SkyfallAccessibilityService): ShotAttempt {
        val res = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            suspendCancellableCoroutine<ShotAttempt> { cont ->
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val buffer = screenshot.hardwareBuffer
                            val attempt: ShotAttempt = try {
                                val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                val copy = hw?.copy(Bitmap.Config.ARGB_8888, false)
                                hw?.recycle()
                                if (copy != null) ShotAttempt.Ok(copy) else ShotAttempt.Error(-1)
                            } catch (_: Throwable) {
                                ShotAttempt.Error(-1)
                            } finally {
                                buffer.close()
                            }
                            if (cont.isActive) {
                                cont.resume(attempt)
                            } else {
                                (attempt as? ShotAttempt.Ok)?.bitmap?.recycle()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(ShotAttempt.Error(errorCode))
                        }
                    },
                )
            }
        }
        return res ?: ShotAttempt.Error(-2)
    }

    private fun encodeBitmapToBase64(bitmap: Bitmap, compressed: CompressedScreen): String? {
        var scaled: Bitmap? = null
        var mutable: Bitmap? = null
        var painted: Bitmap? = null
        return try {
            scaled = if (bitmap.width > MAX_SCREENSHOT_WIDTH) {
                val ratio = MAX_SCREENSHOT_WIDTH.toFloat() / bitmap.width.toFloat()
                val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, MAX_SCREENSHOT_WIDTH, targetHeight, true)
            } else {
                bitmap
            }
            mutable = if (scaled.isMutable && scaled.config == Bitmap.Config.ARGB_8888) {
                scaled
            } else {
                scaled.copy(Bitmap.Config.ARGB_8888, true) ?: return null
            }
            val scale = mutable.width.toFloat() / compressed.displayWidth.coerceAtLeast(1)
            val marks = extractMarks(compressed)
            painted = if (marks.isNotEmpty()) {
                MarkPainter.paint(mutable, marks, scale)
            } else {
                mutable
            }
            val out = ByteArrayOutputStream()
            painted.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (painted != null && painted !== mutable && painted !== scaled && painted !== bitmap && !painted.isRecycled) {
                painted.recycle()
            }
            if (mutable != null && mutable !== scaled && mutable !== bitmap && !mutable.isRecycled) {
                mutable.recycle()
            }
            if (scaled != null && scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun extractMarks(compressed: CompressedScreen): List<ScreenMark> {
        val marks = ArrayList<ScreenMark>()
        for ((idx, node) in compressed.elements) {
            if (!node.isActionable) continue
            val visibleBounds = (node.uncovered ?: node.bounds)
                .clippedToDisplay(compressed.displayWidth, compressed.displayHeight)
            if (!visibleBounds.isEmpty) {
                marks.add(ScreenMark(idx, visibleBounds))
                if (marks.size >= MarkLayout.MAX_MARKS) break
            }
        }
        return marks
    }

    // --- Accessibility tree reading & node resolution ---

    private fun captureSnapshot(service: SkyfallAccessibilityService, deadline: Long): ScreenSnapshot {
        val display = displayBounds(service)
        val width = display.width()
        val height = display.height()
        val density = service.resources.displayMetrics.density
        val budget = TreeBudget(deadline = deadline, maxNodes = MAX_NODES)

        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        if (windows.isEmpty()) {
            val root = runCatching { service.rootInActiveWindow }.getOrNull()
            if (root != null) {
                val pkg = root.packageName?.toString()
                if (pkg != IdleWaiter.OWN_PACKAGE) {
                    val uiRoot = convertNode(root, -1, emptyList(), emptyList(), width, height, budget)
                    return ScreenSnapshot(
                        packageName = pkg,
                        displayWidth = width,
                        displayHeight = height,
                        roots = listOf(uiRoot),
                        density = density,
                        truncated = budget.truncated,
                    )
                }
            }
            return ScreenSnapshot(
                packageName = null,
                displayWidth = width,
                displayHeight = height,
                roots = emptyList(),
                density = density,
            )
        }

        val covers = windows.map { w -> w.layer to (if (coversBelow(w)) regionRects(w) else emptyList()) }
        val appRoots = ArrayList<UiNode>()
        val otherRoots = ArrayList<UiNode>()
        val systemIds = HashSet<Int>()
        var activePackage: String? = null
        var firstAppPackage: String? = null
        var ownApp = false
        var activeIsSystem = false
        var keyboardVisible = false

        for (w in windows) {
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                keyboardVisible = true
                continue
            }
            if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            val root = w.root ?: continue
            val pkg = root.packageName?.toString()
            val isApp = w.type == AccessibilityWindowInfo.TYPE_APPLICATION
            if (pkg == IdleWaiter.OWN_PACKAGE) {
                if (isApp) ownApp = true
                continue
            }
            if (w.isActive && activePackage == null) {
                activePackage = pkg
                activeIsSystem = !isApp
            }
            if (isApp && firstAppPackage == null) firstAppPackage = pkg

            val above = covers.filter { it.first > w.layer }.flatMap { it.second }
            val uiRoot = convertNode(root, w.id, emptyList(), above, width, height, budget)
            if (isApp) {
                appRoots.add(uiRoot)
            } else {
                otherRoots.add(uiRoot)
                systemIds.add(w.id)
            }
        }

        val packageName = activePackage ?: firstAppPackage
        return ScreenSnapshot(
            packageName = packageName,
            displayWidth = width,
            displayHeight = height,
            roots = appRoots + otherRoots,
            keyboardVisible = keyboardVisible,
            density = density,
            systemWindowIds = systemIds,
            ownAppInFront = packageName == null && ownApp,
            activeIsSystem = activeIsSystem,
            truncated = budget.truncated,
        )
    }

    private fun coversBelow(w: AccessibilityWindowInfo): Boolean = when (w.type) {
        AccessibilityWindowInfo.TYPE_APPLICATION,
        AccessibilityWindowInfo.TYPE_INPUT_METHOD,
        AccessibilityWindowInfo.TYPE_SYSTEM,
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
        -> true
        else -> false
    }

    private fun regionRects(w: AccessibilityWindowInfo): List<ScreenBounds> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val region = Region()
            w.getRegionInScreen(region)
            val out = ArrayList<ScreenBounds>()
            val it = RegionIterator(region)
            val r = Rect()
            while (it.next(r)) {
                out.add(ScreenBounds(r.left, r.top, r.right, r.bottom))
            }
            return out
        }
        val r = Rect()
        w.getBoundsInScreen(r)
        return listOf(ScreenBounds(r.left, r.top, r.right, r.bottom))
    }

    @Suppress("DEPRECATION")
    private fun convertNode(
        n: AccessibilityNodeInfo,
        windowId: Int,
        path: List<Int>,
        above: List<ScreenBounds>,
        width: Int,
        height: Int,
        budget: TreeBudget,
    ): UiNode {
        val bounds = boundsOf(n)
        val visibleToUser = n.isVisibleToUser
        val offScreen = !bounds.isEmpty &&
            (bounds.right <= 0 || bounds.bottom <= 0 || bounds.left >= width || bounds.top >= height)
        val children = ArrayList<UiNode>()
        if (!(offScreen && !visibleToUser) && !budget.spent()) {
            for (i in 0 until n.childCount) {
                if (budget.truncated) break
                val child = n.getChild(i) ?: continue
                children.add(convertNode(child, windowId, path + i, above, width, height, budget))
            }
        }

        var uncovered: ScreenBounds? = null
        var covered = false
        if (above.isNotEmpty() && !bounds.isEmpty) {
            val shown = bounds.clippedToDisplay(width, height)
            val part = TreeCompressor.visiblePart(shown, above)
            if (part == null) covered = true else if (part != shown) uncovered = part
        }

        val acts = if (n.isScrollable) n.actionList else emptyList()
        val down = AccessibilityAction.ACTION_SCROLL_DOWN in acts
        val up = AccessibilityAction.ACTION_SCROLL_UP in acts
        val right = AccessibilityAction.ACTION_SCROLL_RIGHT in acts
        val left = AccessibilityAction.ACTION_SCROLL_LEFT in acts
        val isPassword = n.isPassword

        // Never read text of password nodes
        val safeText = if (isPassword) PASSWORD_MASK else n.text?.toString()
        val safeDesc = if (isPassword) null else n.contentDescription?.toString()

        return UiNode(
            windowId = windowId,
            path = path,
            className = n.className?.toString(),
            text = safeText,
            contentDescription = safeDesc,
            hint = n.hintText?.toString(),
            viewId = n.viewIdResourceName,
            bounds = bounds,
            clickable = n.isClickable,
            longClickable = n.isLongClickable,
            editable = n.isEditable,
            scrollable = n.isScrollable,
            checkable = n.isCheckable,
            checked = n.isChecked,
            enabled = n.isEnabled,
            focused = n.isFocused,
            selected = n.isSelected,
            password = isPassword,
            moreAfter = down || right || AccessibilityAction.ACTION_SCROLL_FORWARD in acts,
            moreBefore = up || left || AccessibilityAction.ACTION_SCROLL_BACKWARD in acts,
            horizontal = (left || right) && !(up || down),
            visibleToUser = visibleToUser,
            hasRange = n.rangeInfo != null,
            uncovered = uncovered,
            covered = covered,
            children = children,
        )
    }

    private fun resolveElementNode(
        service: SkyfallAccessibilityService,
        index: Int,
        summary: ElementSummary,
    ): AccessibilityNodeInfo? {
        val uiNode = lastCompressed?.elements?.get(index)
        if (uiNode != null && uiNode.bounds.centerX == summary.bounds.centerX &&
            uiNode.bounds.centerY == summary.bounds.centerY
        ) {
            resolveUiNode(service, uiNode)?.let { return it }
        }
        return findNodeByBounds(service, summary.bounds)
    }

    private fun resolveUiNode(service: SkyfallAccessibilityService, node: UiNode): AccessibilityNodeInfo? {
        val root = if (node.windowId == -1) {
            runCatching { service.rootInActiveWindow }.getOrNull()
        } else {
            runCatching { service.windows }.getOrNull()
                ?.firstOrNull { it.id == node.windowId }
                ?.root
        } ?: return null

        var cur: AccessibilityNodeInfo? = root
        for (i in node.path) {
            cur = cur?.getChild(i)
            if (cur == null) break
        }
        if (cur != null && matchesAtPath(cur, node)) return cur
        return findByPosition(root, node, 0, MAX_SEARCH_DEPTH)?.first
    }

    private fun matchesAtPath(live: AccessibilityNodeInfo, expected: UiNode): Boolean {
        val cls = live.className?.toString()
        if (expected.className != null && cls != expected.className) return false
        val b = boundsOf(live)
        if (b == expected.bounds) return true
        val liveText = if (expected.password || live.isPassword) expected.text else live.text?.toString()
        val liveDesc = if (expected.password || live.isPassword) expected.contentDescription else live.contentDescription?.toString()
        val keys = listOf(
            expected.viewId to live.viewIdResourceName,
            expected.text to liveText,
            expected.contentDescription to liveDesc,
        )
        if (keys.all { it.first == null }) return false
        return keys.all { (want, got) -> want == null || want == got }
    }

    private fun findByPosition(
        n: AccessibilityNodeInfo,
        expected: UiNode,
        depth: Int,
        maxDepth: Int,
    ): Pair<AccessibilityNodeInfo, Int>? {
        val b = boundsOf(n)
        if (!b.isEmpty && !b.containsPoint(expected.bounds.centerX, expected.bounds.centerY)) return null
        val cls = n.className?.toString()
        val matches = (expected.className == null || cls == expected.className) &&
            abs(b.centerX - expected.bounds.centerX) <= SIZE_SLACK &&
            abs(b.centerY - expected.bounds.centerY) <= SIZE_SLACK &&
            abs(b.width - expected.bounds.width) <= SIZE_SLACK &&
            abs(b.height - expected.bounds.height) <= SIZE_SLACK
        var best: Pair<AccessibilityNodeInfo, Int>? = if (matches) n to depth else null
        if (depth >= maxDepth) return best
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val found = findByPosition(c, expected, depth + 1, maxDepth) ?: continue
            if (best == null || found.second > best.second) best = found
        }
        return best
    }

    private fun findNodeByBounds(service: SkyfallAccessibilityService, target: ScreenBounds): AccessibilityNodeInfo? {
        val roots = runCatching { service.windows }.getOrNull()
            ?.filter {
                it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                    it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }
            ?.mapNotNull { it.root }
            ?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(runCatching { service.rootInActiveWindow }.getOrNull())

        var best: Pair<AccessibilityNodeInfo, Int>? = null
        for (root in roots) {
            val found = findByBoundsRecursive(root, target, 0) ?: continue
            if (best == null || found.second > best.second) best = found
        }
        return best?.first
    }

    private fun findByBoundsRecursive(
        n: AccessibilityNodeInfo,
        target: ScreenBounds,
        depth: Int,
    ): Pair<AccessibilityNodeInfo, Int>? {
        val b = boundsOf(n)
        if (!b.isEmpty && !b.containsPoint(target.centerX, target.centerY)) return null
        val close = abs(b.centerX - target.centerX) <= SIZE_SLACK &&
            abs(b.centerY - target.centerY) <= SIZE_SLACK &&
            abs(b.width - target.width) <= SIZE_SLACK &&
            abs(b.height - target.height) <= SIZE_SLACK
        var best: Pair<AccessibilityNodeInfo, Int>? = if (close) n to depth else null
        if (depth >= MAX_SEARCH_DEPTH) return best
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            val found = findByBoundsRecursive(c, target, depth + 1) ?: continue
            if (best == null || found.second > best.second) best = found
        }
        return best
    }

    private fun performClickAction(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        for (depth in 0..CLICK_PARENT_DEPTH) {
            val n = cur ?: return false
            if (n.isEnabled && n.isClickable && n.isVisibleToUser) {
                return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = n.parent
        }
        return false
    }

    private fun findFocusedEditableNode(service: SkyfallAccessibilityService): AccessibilityNodeInfo? {
        val inputFocused = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (inputFocused != null && inputFocused.packageName?.toString() != IdleWaiter.OWN_PACKAGE) {
            if (inputFocused.isEditable) return inputFocused
        }
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        if (root.packageName?.toString() == IdleWaiter.OWN_PACKAGE) return null
        return findFirstEditable(root, preferFocused = true, depth = 0)
            ?: findFirstEditable(root, preferFocused = false, depth = 0)
    }

    private fun findFirstEditable(
        n: AccessibilityNodeInfo,
        preferFocused: Boolean,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (n.isEditable && n.isVisibleToUser && (!preferFocused || n.isFocused)) return n
        if (depth >= MAX_SEARCH_DEPTH) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            findFirstEditable(c, preferFocused, depth + 1)?.let { return it }
        }
        return null
    }

    private fun findImeSubmitNode(service: SkyfallAccessibilityService): AccessibilityNodeInfo? {
        val imeWindows = runCatching { service.windows }.getOrNull()
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .orEmpty()
        for (w in imeWindows) {
            val root = w.root ?: continue
            findActionNodeByKeywords(root, IME_ACTION_KEYWORDS, depth = 0)?.let { return it }
        }
        return null
    }

    private fun findInAppSubmitNode(service: SkyfallAccessibilityService): AccessibilityNodeInfo? {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        if (root.packageName?.toString() == IdleWaiter.OWN_PACKAGE) return null
        return findActionNodeByKeywords(root, APP_SUBMIT_KEYWORDS, depth = 0)
    }

    private fun findActionNodeByKeywords(
        n: AccessibilityNodeInfo,
        keywords: Set<String>,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (n.isVisibleToUser && n.isClickable && n.isEnabled && !n.isPassword) {
            val label = (n.contentDescription?.toString() ?: n.text?.toString()).orEmpty().trim().lowercase()
            if (label in keywords) return n
        }
        if (depth >= MAX_SEARCH_DEPTH) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            findActionNodeByKeywords(c, keywords, depth + 1)?.let { return it }
        }
        return null
    }

    private fun boundsOf(n: AccessibilityNodeInfo): ScreenBounds {
        val r = Rect()
        n.getBoundsInScreen(r)
        return ScreenBounds(r.left, r.top, r.right, r.bottom)
    }

    // --- Gesture dispatch ---

    private suspend fun dispatchTapGesture(service: SkyfallAccessibilityService, x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS))
            .build()
        return dispatchGesture(service, gesture, TAP_DURATION_MS)
    }

    private suspend fun dispatchSwipeGesture(
        service: SkyfallAccessibilityService,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
    ): Boolean {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGesture(service, gesture, durationMs)
    }

    private suspend fun dispatchGesture(
        service: SkyfallAccessibilityService,
        gesture: GestureDescription,
        durationMs: Long,
    ): Boolean {
        val timeout = durationMs + GESTURE_SLACK_MS
        return withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine { cont ->
                val accepted = service.dispatchGesture(
                    gesture,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    mainHandler,
                )
                if (!accepted && cont.isActive) cont.resume(false)
            }
        } ?: false
    }

    private class TreeBudget(private val deadline: Long, private val maxNodes: Int) {
        private var nodes = 0
        var truncated = false
            private set

        fun spent(): Boolean {
            if (truncated) return true
            if (++nodes > maxNodes || SystemClock.uptimeMillis() > deadline) truncated = true
            return truncated
        }
    }

    private companion object {
        const val TAP_DURATION_MS = 40L
        const val SCROLL_DURATION_MS = 220L
        const val GESTURE_SLACK_MS = 2000L
        const val CAPTURE_HIDE_DELAY_MS = 25L
        const val SCREENSHOT_TIMEOUT_MS = 3000L
        const val MAX_SCREENSHOT_WIDTH = 440
        const val SCREENSHOT_JPEG_QUALITY = 58
        const val READ_BUDGET_MS = 3500L
        const val MAX_NODES = 3000
        const val MAX_SEARCH_DEPTH = 60
        const val CLICK_PARENT_DEPTH = 3
        const val SIZE_SLACK = 8
        const val PASSWORD_MASK = "[password]"
        const val GMAIL_PACKAGE = "com.google.android.gm"
        val IME_ACTION_KEYWORDS = setOf("search", "send", "go", "done", "enter", "next", "submit")
        val APP_SUBMIT_KEYWORDS = setOf("send", "search", "submit")
    }
}
