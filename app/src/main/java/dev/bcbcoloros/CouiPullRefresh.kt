package dev.bcbcoloros

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.itos.coui.theme.CouiTheme
import kotlin.math.roundToInt

private val CouiRefreshThreshold = 64.dp
private const val CouiPullDragCoefficient = 0.5f
private const val CouiPullMaxFactor = 1.6f
private val CouiRefreshIndicatorSize = 24.dp

/**
 * COUI 下拉刷新：内容到顶且大标题完全展开后才接手势。
 * 指示器叠在标题下方，不把整页内容挤下去。
 */
@Composable
internal fun CouiPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    collapsedFraction: Float,
    indicatorTop: Dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { CouiRefreshThreshold.toPx() }
    val indicatorSizePx = with(density) { CouiRefreshIndicatorSize.toPx() }
    val indicatorTopPx = with(density) { indicatorTop.toPx() }
    val indicatorGapPx = with(density) { 8.dp.toPx() }
    val pull = remember { mutableFloatStateOf(0f) }
    val atTop = remember { mutableStateOf(true) }
    val currentOnRefresh = rememberUpdatedState(onRefresh)
    val canPullDown = rememberUpdatedState(collapsedFraction <= 0.01f)
    val connection = remember(thresholdPx) {
        CouiPullToRefreshConnection(
            pull = pull,
            atTop = atTop,
            thresholdPx = thresholdPx,
            canPullDown = canPullDown,
            onRefresh = currentOnRefresh,
        )
    }
    LaunchedEffect(isRefreshing) {
        pull.floatValue = if (isRefreshing) thresholdPx else 0f
    }
    val visiblePull = if (isRefreshing) maxOf(pull.floatValue, thresholdPx) else pull.floatValue
    Box(modifier = modifier.nestedScroll(connection)) {
        content()
        if (visiblePull > 0f) {
            CouiRefreshSpinner(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset {
                        IntOffset(
                            0,
                            (indicatorTopPx - indicatorSizePx - indicatorGapPx + visiblePull * 0.35f).roundToInt(),
                        )
                    }
                    .size(CouiRefreshIndicatorSize),
            )
        }
    }
}

@Composable
private fun CouiRefreshSpinner(modifier: Modifier = Modifier) {
    val color = CouiTheme.colorScheme.accent
    val track = CouiTheme.colorScheme.outlineVariant
    val transition = rememberInfiniteTransition(label = "couiRefresh")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "couiRefreshAngle",
    )
    Canvas(modifier = modifier) {
        val stroke = 3.dp.toPx()
        val diameter = (size.minDimension - stroke).coerceAtLeast(0f)
        drawCircle(
            color = track,
            radius = diameter / 2f,
            style = Stroke(width = stroke),
        )
        rotate(degrees = angle) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 270f,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

private class CouiPullToRefreshConnection(
    private val pull: MutableFloatState,
    private val atTop: MutableState<Boolean>,
    private val thresholdPx: Float,
    private val canPullDown: State<Boolean>,
    private val onRefresh: State<() -> Unit>,
) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (available.y < 0f) {
            if (pull.floatValue <= 0f) return Offset.Zero
            val consumed = (-available.y).coerceAtMost(pull.floatValue)
            pull.floatValue -= consumed
            return Offset(0f, -consumed)
        }
        if (available.y <= 0f || !atTop.value || !canPullDown.value) return Offset.Zero
        pull.floatValue = (pull.floatValue + available.y * CouiPullDragCoefficient)
            .coerceAtMost(thresholdPx * CouiPullMaxFactor)
        return Offset(0f, available.y)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput) {
            atTop.value = pull.floatValue > 0f || available.y > 0f
        }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (pull.floatValue >= thresholdPx && canPullDown.value) onRefresh.value()
        pull.floatValue = 0f
        return Velocity.Zero
    }
}
