package dev.bcbcoloros

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.itos.coui.icon.Icon
import com.itos.coui.icons.CouiIcons
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Scaffold
import com.itos.coui.scroll.couiVerticalScroll
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.LargeTopAppBar
import com.itos.coui.topappbar.TopAppBarButton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal val CouiPageEasing = CubicBezierEasing(0.3f, 0.1f, 0.3f, 1f)
internal const val CouiPageDurationMs = 350
internal const val CouiCoveredShift = 0.30f
internal const val CouiGestureCoveredShift = 0.25f
internal const val CouiCoveredDim = 0.42f

/**
 * ColorOS 17 会拦截边缘返回，却把进度计算交给应用，结果 BackEvent.progress 一直是 0。
 * 窗口比屏幕宽 1px 后，系统会重新下发原生预测式返回的手指位置。左右侧滑都走这套回调。
 */
@Composable
internal fun CouiBackGestureTracking() {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    DisposableEffect(view, configuration) {
        preferHighRefreshRate(view)
        val restore = if (!view.isInEditMode) widenWindowForNativeBack(view) else null
        onDispose { restore?.invoke() }
    }
}

internal fun BackEventCompat.travelFromEdge(width: Float): Float {
    val x = if (touchX.isFinite()) touchX else 0f
    return if (swipeEdge == BackEventCompat.EDGE_RIGHT) {
        (width - x).coerceAtLeast(0f)
    } else {
        x.coerceAtLeast(0f)
    }
}

internal fun backGestureFraction(event: BackEventCompat, widthPx: Float): Float {
    val width = widthPx.coerceAtLeast(1f)
    if (event.touchX.isFinite()) {
        return (event.travelFromEdge(width) / width).coerceIn(0f, 1f)
    }
    return if (event.progress.isFinite()) event.progress.coerceIn(0f, 1f) else 0f
}

private fun preferHighRefreshRate(view: View) {
    if (Build.VERSION.SDK_INT >= 35) {
        view.requestedFrameRate = 120f
    }
    val activity = view.context.findActivity() ?: return
    val attrs = activity.window.attributes
    val mode = activity.display?.supportedModes
        ?.filter { candidate ->
            candidate.refreshRate >= 119f &&
                candidate.physicalWidth == activity.display.mode.physicalWidth &&
                candidate.physicalHeight == activity.display.mode.physicalHeight
        }
        ?.maxByOrNull { it.refreshRate }
    var changed = false
    if (attrs.preferredRefreshRate != 120f) {
        attrs.preferredRefreshRate = 120f
        changed = true
    }
    if (mode != null && attrs.preferredDisplayModeId != mode.modeId) {
        attrs.preferredDisplayModeId = mode.modeId
        changed = true
    }
    if (changed) activity.window.attributes = attrs
}

private fun widenWindowForNativeBack(view: View): (() -> Unit)? {
    if (Build.VERSION.SDK_INT < 36) return null
    val activity = view.context.findActivity() ?: return null
    if (activity.isInMultiWindowMode) return null
    val windowManager = activity.windowManager
    val display = windowManager.maximumWindowMetrics.bounds
    if (windowManager.currentWindowMetrics.bounds != display) return null
    val window = activity.window
    val before = window.attributes
    val oldWidth = before.width
    val hadNoLimits = before.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS != 0
    val height = if (before.height > 0) before.height else display.height()
    window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    window.setLayout(display.width() + 1, height)
    return {
        window.setLayout(oldWidth, window.attributes.height)
        if (!hadNoLimits) window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun rememberScreenCorner(): Dp {
    val view = LocalView.current
    val density = LocalDensity.current
    return remember(view, density) {
        val radiusPx = if (Build.VERSION.SDK_INT >= 31) {
            view.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0
        } else {
            0
        }
        if (radiusPx > 0) with(density) { radiusPx.toDp() } else 28.dp
    }
}

@Composable
internal fun CouiBackButton(onBack: () -> Unit) {
    TopAppBarButton(onClick = onBack) {
        Icon(
            imageVector = CouiIcons.Filled.Back,
            contentDescription = "返回",
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
internal fun CouiTabPage(
    title: String,
    modifier: Modifier = Modifier,
    extraBottom: Dp = 0.dp,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val scrollState = rememberScrollState()
    val behavior = CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val density = LocalDensity.current
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(behavior.nestedScrollConnection),
        containerColor = colors.background,
        topBar = {
            LargeTopAppBar(
                title = { Text(text = title, kind = CouiTextKind.HomeTitle) },
                scrollBehavior = behavior,
                dark = CouiTheme.isDark,
            )
        },
    ) { padding ->
        val contentPadding = behavior.state.contentPadding(padding, density)
        val topInset = contentPadding.calculateTopPadding()
        val bottomInset = contentPadding.calculateBottomPadding() + extraBottom
        val pageBody: @Composable () -> Unit = {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .couiVerticalScroll(scrollState)
                    .consumeWindowInsets(padding),
            ) {
                Spacer(Modifier.height(topInset + 6.dp))
                content()
                Spacer(Modifier.height(28.dp + bottomInset))
            }
        }
        if (onRefresh != null) {
            CouiPullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = onRefresh,
                collapsedFraction = behavior.state.collapsedFraction,
                indicatorTop = topInset,
                modifier = Modifier.fillMaxSize(),
                content = { pageBody() },
            )
        } else {
            pageBody()
        }
    }
}

@Composable
internal fun CouiSecondaryPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val scrollState = rememberScrollState()
    val behavior = CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(behavior.nestedScrollConnection),
        containerColor = colors.background,
        topBar = {
            LargeTopAppBar(
                title = { Text(text = title, kind = CouiTextKind.HomeTitle) },
                navigationIcon = { CouiBackButton(onBack) },
                scrollBehavior = behavior,
                dark = CouiTheme.isDark,
            )
        },
    ) { padding ->
        val contentPadding = behavior.state.contentPadding(padding, LocalDensity.current)
        val topInset = contentPadding.calculateTopPadding()
        val bottomInset = contentPadding.calculateBottomPadding()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .couiVerticalScroll(scrollState)
                .consumeWindowInsets(padding),
        ) {
            Spacer(Modifier.height(topInset + 6.dp))
            content()
            Spacer(Modifier.height(28.dp + bottomInset))
        }
    }
}

@Composable
internal fun CouiStackHost(
    secondaryKey: String,
    onSecondaryChange: (String) -> Unit,
    root: @Composable () -> Unit,
    secondary: @Composable (key: String, onBack: () -> Unit) -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val corner = rememberScreenCorner()
    val view = LocalView.current
    var shownKey by remember { mutableStateOf(secondaryKey) }
    val progress = remember { Animatable(if (secondaryKey.isEmpty()) 0f else 1f) }
    val gestureDriving = remember { mutableStateOf(false) }
    val gestureShift = remember { mutableFloatStateOf(CouiCoveredShift) }
    val dragProgress = remember { mutableFloatStateOf(if (secondaryKey.isEmpty()) 0f else 1f) }
    val closeSecondary = { onSecondaryChange("") }
    fun pageProgress(): Float = if (gestureDriving.value) dragProgress.floatValue else progress.value

    LaunchedEffect(secondaryKey) {
        if (secondaryKey.isNotEmpty()) {
            val needsEnter = shownKey != secondaryKey || progress.value < 0.999f
            shownKey = secondaryKey
            if (!gestureDriving.value && needsEnter) {
                if (progress.value < 0.02f) progress.snapTo(0f)
                gestureShift.floatValue = CouiCoveredShift
                progress.animateTo(1f, tween(CouiPageDurationMs, easing = CouiPageEasing))
            }
        } else if (shownKey.isNotEmpty() && !gestureDriving.value) {
            gestureShift.floatValue = CouiCoveredShift
            progress.animateTo(0f, tween(CouiPageDurationMs, easing = CouiPageEasing))
            shownKey = ""
            progress.snapTo(0f)
        }
    }

    PredictiveBackHandler(enabled = shownKey.isNotEmpty()) { events ->
        dragProgress.floatValue = progress.value
        gestureDriving.value = true
        gestureShift.floatValue = CouiGestureCoveredShift
        try {
            events.collect { event ->
                val width = view.width.toFloat().coerceAtLeast(1f)
                dragProgress.floatValue = (1f - backGestureFraction(event, width)).coerceIn(0f, 1f)
            }
            withContext(NonCancellable) {
                progress.snapTo(dragProgress.floatValue)
                gestureDriving.value = false
                progress.animateTo(0f, spring(dampingRatio = 1f, stiffness = 400f))
                // 先卸掉二级页，再通知上层。否则返回动画结束后 handler 仍挂着，下一次侧滑会把刚才的返回再播一遍。
                shownKey = ""
                progress.snapTo(0f)
                onSecondaryChange("")
            }
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                if (shownKey.isNotEmpty()) {
                    progress.snapTo(dragProgress.floatValue)
                    gestureDriving.value = false
                    progress.animateTo(1f, spring(dampingRatio = 1f, stiffness = 450f))
                }
            }
            throw cancel
        } finally {
            gestureDriving.value = false
            gestureShift.floatValue = CouiCoveredShift
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = -pageProgress() * size.width * gestureShift.floatValue
                },
        ) {
            root()
            if (shownKey.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = CouiCoveredDim * pageProgress() }
                        .background(Color.Black)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                )
            }
        }
        if (shownKey.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = pageProgress()
                        translationX = (1f - p) * size.width
                        clip = p < 0.999f
                        shape = RoundedCornerShape(corner)
                        shadowElevation = if (p < 0.999f) 18f else 0f
                    }
                    .background(colors.background),
            ) {
                secondary(shownKey, closeSecondary)
            }
        }
    }
}
