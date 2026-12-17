package com.skyfall.android.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.skyfall.android.core.AgentPhase
import com.skyfall.android.core.AgentUiState
import com.skyfall.android.core.OverlayHooks
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.ui.theme.SkyfallColors
import com.skyfall.android.ui.theme.SkyfallTheme
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Manages two TYPE_ACCESSIBILITY_OVERLAY windows:
 * 1) Top Dynamic Island Pill (Skydive-style obsidian capsule with 1px specular border).
 * 2) Full-screen Click-Through Target Highlight Layer (unobstructed screen, crisp target box only).
 */
class DynamicIslandOverlay(
    private val context: Context,
    private val uiState: StateFlow<AgentUiState>,
) : OverlayHooks {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleOwner = OverlayLifecycleOwner()

    private var pillView: ComposeView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var fxView: ComposeView? = null
    private var shown = false
    private var captureHidden = false
    private var isQuickTypeOpen by mutableStateOf(false)
    private var quickTypeText by mutableStateOf("")

    fun show() {
        runOnMain {
            if (shown) return@runOnMain
            lifecycleOwner.resume()
            try {
                val fx = createFxView()
                val fxParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    title = "SkyfallFX"
                }

                val pill = createPillView()
                val statusBarOffsetPx = computeStatusBarOffsetPx()
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = statusBarOffsetPx
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    title = "SkyfallIsland"
                }

                wm.addView(fx, fxParams)
                fxView = fx
                wm.addView(pill, params)
                pillView = pill
                pillParams = params
                shown = true
                applyVisibility()
            } catch (e: WindowManager.BadTokenException) {
                Log.w(TAG, "BadTokenException adding overlay windows; will retry on next attach", e)
                cleanupViewsOnly()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to add overlay windows", e)
                cleanupViewsOnly()
            }
        }
    }

    override fun setCaptureHidden(hidden: Boolean) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            captureHidden = hidden
            applyVisibility()
        } else {
            val latch = CountDownLatch(1)
            mainHandler.post {
                captureHidden = hidden
                applyVisibility()
                latch.countDown()
            }
            try {
                latch.await(150L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun destroy() {
        runOnMain {
            setQuickTypeOpenImmediate(false)
            cleanupViewsOnly()
            lifecycleOwner.destroy()
        }
    }

    private fun updateQuickTypeOpen(open: Boolean) {
        runOnMain {
            setQuickTypeOpenImmediate(open)
        }
    }

    @Suppress("DEPRECATION")
    private fun setQuickTypeOpenImmediate(open: Boolean) {
        isQuickTypeOpen = open
        if (!open) {
            quickTypeText = ""
        }
        val view = pillView ?: return
        val params = pillParams ?: return
        if (open) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        if (view.isAttachedToWindow) {
            try {
                wm.updateViewLayout(view, params)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to update pill focusable flags", e)
            }
        }
    }

    private fun cleanupViewsOnly() {
        shown = false
        isQuickTypeOpen = false
        quickTypeText = ""
        pillParams?.let { params ->
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            pillView?.let { v ->
                if (v.isAttachedToWindow) {
                    try {
                        wm.updateViewLayout(v, params)
                    } catch (_: RuntimeException) {
                    }
                }
            }
        }
        pillView?.let { v ->
            try {
                wm.removeViewImmediate(v)
            } catch (_: RuntimeException) {
            }
        }
        fxView?.let { v ->
            try {
                wm.removeViewImmediate(v)
            } catch (_: RuntimeException) {
            }
        }
        pillView = null
        pillParams = null
        fxView = null
        lifecycleOwner.pause()
    }

    private fun applyVisibility() {
        val visibility = if (captureHidden) View.INVISIBLE else View.VISIBLE
        fxView?.visibility = visibility
        pillView?.visibility = visibility
    }

    private fun computeStatusBarOffsetPx(): Int {
        val density = context.resources.displayMetrics.density
        val baseOffset = (8f * density).roundToInt()
        val cutoutTop = runCatching {
            wm.currentWindowMetrics.windowInsets.displayCutout?.safeInsetTop ?: 0
        }.getOrDefault(0)
        return if (cutoutTop > 0) {
            (cutoutTop * 0.22f).roundToInt().coerceAtLeast(baseOffset)
        } else {
            baseOffset
        }
    }

    private fun createPillView(): ComposeView =
        ComposeView(context).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setContent {
                SkyfallTheme {
                    val state by uiState.collectAsState()
                    LaunchedEffect(state.phase, isQuickTypeOpen) {
                        if (state.phase != AgentPhase.IDLE && isQuickTypeOpen) {
                            updateQuickTypeOpen(false)
                        }
                    }
                    DynamicIslandPill(
                        state = state,
                        isQuickTypeOpen = isQuickTypeOpen,
                        quickTypeText = quickTypeText,
                        onQuickTypeTextChange = { quickTypeText = it },
                        onOpenQuickType = { updateQuickTypeOpen(true) },
                        onCloseQuickType = { updateQuickTypeOpen(false) },
                        onSubmitQuickType = { text ->
                            val trimmed = text.trim()
                            updateQuickTypeOpen(false)
                            if (trimmed.isNotEmpty()) {
                                ServiceBridge.onSubmitVoiceOrText?.invoke(trimmed)
                            }
                        },
                    )
                }
            }
        }

    private fun createFxView(): ComposeView =
        ComposeView(context).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(lifecycleOwner)
            setContent {
                SkyfallTheme {
                    val state by uiState.collectAsState()
                    ScreenFxLayer(state = state)
                }
            }
        }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val TAG = "SkyfallIslandOverlay"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DynamicIslandPill(
    state: AgentUiState,
    isQuickTypeOpen: Boolean,
    quickTypeText: String,
    onQuickTypeTextChange: (String) -> Unit,
    onOpenQuickType: () -> Unit,
    onCloseQuickType: () -> Unit,
    onSubmitQuickType: (String) -> Unit,
) {
    val isPulsing = state.phase in setOf(
        AgentPhase.LISTENING,
        AgentPhase.THINKING,
        AgentPhase.ACTING,
        AgentPhase.LIVE,
    )
    val bumpTransition = rememberInfiniteTransition(label = "pillBump")
    val bumpProgress by bumpTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 760, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pillBumpFloat",
    )
    val pulseFactor = if (isPulsing) bumpProgress else 0f

    val borderColor by animateColorAsState(
        targetValue = when (state.phase) {
            AgentPhase.CONFIRMING -> SkyfallColors.SemanticAmber.copy(alpha = 0.65f)
            AgentPhase.ERROR -> SkyfallColors.LiveCrimson.copy(alpha = 0.70f)
            else -> if (isPulsing) {
                Color.White.copy(alpha = 0.22f + pulseFactor * 0.22f)
            } else {
                SkyfallColors.BorderGlass
            }
        },
        animationSpec = tween(180),
        label = "pillBorder",
    )

    val targetWidth by animateDpAsState(
        targetValue = when {
            state.phase == AgentPhase.IDLE && isQuickTypeOpen -> 318.dp
            state.phase == AgentPhase.IDLE -> 158.dp
            state.phase == AgentPhase.CONFIRMING -> 320.dp
            state.phase == AgentPhase.LISTENING -> 296.dp
            state.phase == AgentPhase.DONE || state.phase == AgentPhase.ERROR -> 284.dp
            else -> 298.dp
        },
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "pillWidth",
    )

    val shape = RoundedCornerShape(24.dp)
    val pillSlot = if (state.phase == AgentPhase.IDLE && isQuickTypeOpen) {
        "QUICK_TYPE"
    } else {
        state.phase.name
    }

    Box(
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .graphicsLayer {
                val s = 1f + pulseFactor * 0.026f
                scaleX = s
                scaleY = s
            }
            .shadow(elevation = 10.dp, shape = shape, clip = false)
            .width(targetWidth)
            .clip(shape)
            .background(SkyfallColors.PillBg)
            .border(width = 1.dp, color = borderColor, shape = shape)
            .combinedClickable(
                onClick = {
                    if (isQuickTypeOpen && state.phase == AgentPhase.IDLE) {
                        return@combinedClickable
                    }
                    when (state.phase) {
                        AgentPhase.IDLE,
                        AgentPhase.DONE,
                        AgentPhase.ERROR -> ServiceBridge.onStartListeningRequest?.invoke()
                        else -> Unit
                    }
                },
                onLongClick = {
                    ServiceBridge.onOpenMainApp?.invoke()
                },
            ),
    ) {
        AnimatedContent(
            targetState = pillSlot,
            transitionSpec = {
                fadeIn(tween(170, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(110, easing = FastOutSlowInEasing))
            },
            label = "pillContent",
        ) { slot ->
            when (slot) {
                "QUICK_TYPE" -> QuickTypeDrawerContent(
                    text = quickTypeText,
                    onTextChange = onQuickTypeTextChange,
                    onSubmit = { onSubmitQuickType(quickTypeText) },
                    onClose = onCloseQuickType,
                )
                AgentPhase.IDLE.name -> IdlePillContent(onOpenQuickType = onOpenQuickType)
                AgentPhase.LISTENING.name -> ListeningPillContent(state)
                AgentPhase.THINKING.name,
                AgentPhase.ACTING.name -> WorkingPillContent(state)
                AgentPhase.CONFIRMING.name -> ConfirmingCardContent(state)
                AgentPhase.GUIDING.name -> GuidingPillContent(state)
                AgentPhase.LIVE.name -> LivePillContent(state)
                AgentPhase.DONE.name -> ResultPillContent(state, isError = false)
                else -> ResultPillContent(state, isError = true)
            }
        }
    }
}

@Composable
private fun IdlePillContent(onOpenQuickType: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(SkyfallColors.AccentSecondary),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Skyfall",
                color = SkyfallColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(SkyfallColors.ElevatedSurface)
                    .clickable(onClick = onOpenQuickType),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Keyboard,
                    contentDescription = "Quick type",
                    tint = SkyfallColors.TextSecondary,
                    modifier = Modifier.size(13.dp),
                )
            }
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = "Voice command",
                tint = SkyfallColors.TextPrimary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun QuickTypeDrawerContent(
    text: String,
    onTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(SkyfallColors.ElevatedSurface)
                .border(1.dp, SkyfallColors.BorderSubtle, RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (text.isEmpty()) {
                Text(
                    text = "Control phone...",
                    color = SkyfallColors.TextMuted,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                singleLine = true,
                textStyle = TextStyle(
                    color = SkyfallColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(SkyfallColors.AccentPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(
                    if (text.isNotBlank()) SkyfallColors.AccentPrimary else SkyfallColors.ElevatedSurface,
                )
                .clickable(enabled = text.isNotBlank(), onClick = onSubmit),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = "Send command",
                tint = if (text.isNotBlank()) SkyfallColors.OnAccentPrimary else SkyfallColors.TextMuted,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(SkyfallColors.ElevatedSurface)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Close quick type",
                tint = SkyfallColors.TextSecondary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun ListeningPillContent(state: AgentUiState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonochromeWaveformDots()
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = state.partialTranscript.ifBlank { "Listening" },
            color = SkyfallColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(SkyfallColors.ElevatedSurface)
                .clickable { ServiceBridge.onCancelListeningRequest?.invoke() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Cancel listening",
                tint = SkyfallColors.TextSecondary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun MonochromeWaveformDots() {
    val transition = rememberInfiniteTransition(label = "bars")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavePhase",
    )

    Canvas(modifier = Modifier.size(width = 20.dp, height = 16.dp)) {
        val barWidth = 2.5.dp.toPx()
        val gap = 2.5.dp.toPx()
        val minH = 4.dp.toPx()
        val maxExtraH = 10.dp.toPx()
        for (i in 0 until 4) {
            val factor = (sin(phase + i * 0.9f) + 1f) * 0.5f
            val h = minH + factor * maxExtraH
            val x = i * (barWidth + gap)
            val top = (size.height - h) * 0.5f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.88f),
                topLeft = Offset(x, top),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth * 0.5f, barWidth * 0.5f),
            )
        }
    }
}

@Composable
private fun SkydiveBumpingDots() {
    val transition = rememberInfiniteTransition(label = "bumpDots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(860, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bumpPhase",
    )

    Canvas(modifier = Modifier.size(width = 22.dp, height = 16.dp)) {
        val baseRadius = 2.6.dp.toPx()
        val step = 7.dp.toPx()
        val centerY = size.height * 0.5f
        for (i in 0 until 3) {
            val wave = sin(phase + i * 1.15f)
            val yOffset = wave * 3.2.dp.toPx()
            val scale = 0.88f + ((wave + 1f) * 0.5f) * 0.34f
            drawCircle(
                color = Color.White.copy(alpha = 0.72f + ((wave + 1f) * 0.5f) * 0.28f),
                radius = baseRadius * scale,
                center = Offset(x = baseRadius + i * step, y = centerY - yOffset),
            )
        }
    }
}

@Composable
private fun WorkingPillContent(state: AgentUiState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SkydiveBumpingDots()
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = state.stepLabel.ifBlank { state.statusText },
            color = SkyfallColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(10.dp))
        SkydiveStopButton(contentDescription = "Stop") {
            ServiceBridge.onStopAllRequest?.invoke()
        }
    }
}

@Composable
private fun ConfirmingCardContent(state: AgentUiState) {
    val reason = state.confirmReason.ifBlank {
        state.targetLabel.ifBlank { "Sensitive action requires approval" }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Security,
                contentDescription = null,
                tint = SkyfallColors.SemanticAmber,
                modifier = Modifier.size(17.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Confirm action",
                color = SkyfallColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = reason,
            color = SkyfallColors.TextSecondary,
            fontSize = 12.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(SkyfallColors.ElevatedSurface)
                    .clickable { ServiceBridge.onConfirmDecision?.invoke(false) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Cancel",
                    color = SkyfallColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(SkyfallColors.AccentPrimary)
                    .clickable { ServiceBridge.onConfirmDecision?.invoke(true) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Allow",
                    color = SkyfallColors.OnAccentPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun GuidingPillContent(state: AgentUiState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Explore,
            contentDescription = null,
            tint = SkyfallColors.AccentPrimary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = state.stepLabel.ifBlank { state.statusText },
            color = SkyfallColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        SkydiveStopButton(contentDescription = "Done guiding") {
            ServiceBridge.onStopAllRequest?.invoke()
        }
    }
}

@Composable
private fun LivePillContent(state: AgentUiState) {
    val liveText = state.partialTranscript.ifBlank {
        state.stepLabel.ifBlank { "Live" }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(SkyfallColors.ElevatedSurface)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(SkyfallColors.LiveCrimson),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = "LIVE",
                color = SkyfallColors.TextPrimary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = liveText,
            color = SkyfallColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        SkydiveStopButton(contentDescription = "End live session") {
            ServiceBridge.onStopLiveModeRequest?.invoke()
        }
    }
}

@Composable
private fun ResultPillContent(state: AgentUiState, isError: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Check,
            contentDescription = null,
            tint = if (isError) SkyfallColors.LiveCrimson else SkyfallColors.TextPrimary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = state.statusText.ifBlank { if (isError) "Stopped" else "Done" },
            color = SkyfallColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Iconic Skydive stop button: solid high-contrast white circle with centered black square.
 */
@Composable
private fun SkydiveStopButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(SkyfallColors.AccentPrimary)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(SkyfallColors.OnAccentPrimary),
        )
    }
}

@Composable
private fun ScreenFxLayer(state: AgentUiState) {
    val isTargetingPhase = state.phase in setOf(
        AgentPhase.ACTING,
        AgentPhase.CONFIRMING,
        AgentPhase.GUIDING,
        AgentPhase.LIVE,
    )
    val targetBounds = state.targetBounds

    var windowOriginX by remember { mutableIntStateOf(0) }
    var windowOriginY by remember { mutableIntStateOf(0) }
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var containerHeightPx by remember { mutableIntStateOf(0) }

    // Unobstructed full-screen overlay: NO glowing neon screen edges, only crisp target box when acting/guiding.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                containerWidthPx = coords.size.width
                containerHeightPx = coords.size.height
            },
    ) {
        if (isTargetingPhase && targetBounds != null && !targetBounds.isEmpty) {
            val highlightColor = when (state.phase) {
                AgentPhase.CONFIRMING -> SkyfallColors.SemanticAmber
                else -> SkyfallColors.AccentPrimary
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val left = (targetBounds.left - windowOriginX).toFloat()
                val top = (targetBounds.top - windowOriginY).toFloat()
                val w = targetBounds.width.toFloat()
                val h = targetBounds.height.toFloat()

                drawRoundRect(
                    color = highlightColor.copy(alpha = 0.12f),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                )
                drawRoundRect(
                    color = highlightColor.copy(alpha = 0.90f),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            if (state.targetLabel.isNotBlank()) {
                TargetLabelTag(
                    bounds = targetBounds,
                    label = state.targetLabel,
                    containerWidthPx = containerWidthPx,
                    containerHeightPx = containerHeightPx,
                )
            }
        }
    }
}

@Composable
private fun TargetLabelTag(
    bounds: ScreenBounds,
    label: String,
    containerWidthPx: Int,
    containerHeightPx: Int,
) {
    val density = LocalDensity.current
    val tagHeightPx = with(density) { 28.dp.roundToPx() }
    val marginPx = with(density) { 8.dp.roundToPx() }
    val maxTagWidthPx = with(density) { 220.dp.roundToPx() }

    val xPx = if (containerWidthPx > 0) {
        bounds.left.coerceIn(marginPx, (containerWidthPx - maxTagWidthPx - marginPx).coerceAtLeast(marginPx))
    } else {
        bounds.left
    }
    val yPx = when {
        bounds.top - tagHeightPx - marginPx > marginPx -> bounds.top - tagHeightPx - marginPx
        containerHeightPx > 0 -> (bounds.bottom + marginPx).coerceAtMost(
            (containerHeightPx - tagHeightPx - marginPx).coerceAtLeast(marginPx),
        )
        else -> bounds.bottom + marginPx
    }

    Box(
        modifier = Modifier
            .offset { IntOffset(xPx, yPx) }
            .widthIn(max = 220.dp)
            .shadow(elevation = 6.dp, shape = RoundedCornerShape(10.dp), clip = false)
            .clip(RoundedCornerShape(10.dp))
            .background(SkyfallColors.PillBg)
            .border(1.dp, SkyfallColors.BorderGlass, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = SkyfallColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
