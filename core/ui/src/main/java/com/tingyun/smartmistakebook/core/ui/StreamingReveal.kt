package com.tingyun.smartmistakebook.core.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.tingyun.smartmistakebook.core.model.takeBudgetChars
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

/**
 * 连续揭示的纯函数：给定当前水位、目标长度与这一帧的时长，返回下一帧的水位。
 *
 * 与旧的 `remaining / 20` 比例步长不同，这里按**时间**推进：上游 120ms 才来一批文本，
 * 水位仍在每一帧连续前进；积压越多追赶越快，但有上界，不会一帧把整段冲出来。
 *
 * @param current 当前已揭示的字符数（浮点，允许半字符水位）
 * @param target 当前完整文本长度
 * @param dtSeconds 距上一帧的秒数
 * @param streaming 上游是否仍在流式输出；结束后用更快的收尾速度追平
 */
internal fun advanceStreamingReveal(
    current: Float,
    target: Int,
    dtSeconds: Float,
    streaming: Boolean,
): Float {
    val targetF = target.toFloat()
    if (current >= targetF) return targetF
    if (current < 0f) return 0f
    val dt = dtSeconds.coerceIn(0f, MAX_FRAME_SECONDS)
    val remaining = targetF - current
    val base = if (streaming) STREAMING_CHARS_PER_SECOND else CATCH_UP_CHARS_PER_SECOND
    val catchUp = (remaining * CATCH_UP_FACTOR).coerceAtMost(MAX_CATCH_UP_CHARS_PER_SECOND)
    return (current + (base + catchUp) * dt).coerceAtMost(targetF)
}

@Composable
internal fun rememberStreamingReveal(
    target: Int,
    streaming: Boolean,
    resetKey: Any? = Unit,
): Float {
    var revealed by remember(resetKey) { mutableFloatStateOf(0f) }
    val targetState = rememberUpdatedState(target)
    val streamingState = rememberUpdatedState(streaming)
    LaunchedEffect(resetKey) {
        var lastFrame = withFrameNanos { it }
        while (isActive) {
            val currentTarget = targetState.value
            if (revealed < currentTarget) {
                val now = withFrameNanos { it }
                val dtSeconds = (now - lastFrame).toDouble().div(1_000_000_000.0).toFloat()
                lastFrame = now
                revealed = advanceStreamingReveal(
                    current = revealed,
                    target = currentTarget,
                    dtSeconds = dtSeconds,
                    streaming = streamingState.value,
                )
            } else {
                if (revealed > currentTarget) revealed = currentTarget.toFloat()
                // 追平后挂起，等目标真正变化再醒；不按 60fps 空转。
                snapshotFlow { targetState.value }.first { it != currentTarget }
                lastFrame = withFrameNanos { it }
            }
        }
    }
    return revealed
}

/**
 * 流式正文的“水边”：把最后约 28dp 做透明渐隐。文字本身不改色/不改字体，
 * 只是让新出现的那一行像从水里漫出来，而不是硬切一条边。
 */
internal fun Modifier.streamingWaterEdge(active: Boolean = true): Modifier {
    if (!active) return this
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            if (size.height <= 0f) return@drawWithContent
            val fadePx = 28.dp.toPx().coerceAtMost(size.height * MAX_EDGE_FRACTION)
            if (fadePx <= 0f) return@drawWithContent
            val solidUntil = ((size.height - fadePx) / size.height).coerceIn(0f, 1f)
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to Color.Black,
                        solidUntil to Color.Black,
                        1f to Color.Transparent,
                    ),
                ),
                blendMode = BlendMode.DstIn,
            )
        }
}

/**
 * 纯文本的连续揭示 + 水边。思考卡流式正文使用它：不做每帧 Markdown 解析，
 * 等思考结束后再切回完整 Markdown。
 */
@Composable
internal fun StreamingRevealText(
    text: String,
    streaming: Boolean,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Ink,
    resetKey: Any? = Unit,
) {
    val revealed = rememberStreamingReveal(
        target = text.length,
        streaming = streaming,
        resetKey = resetKey,
    )
    val visible = remember(text, revealed) {
        text.takeBudgetChars(revealed.roundToInt().coerceIn(0, text.length))
    }
    Text(
        text = visible,
        modifier = modifier.then(if (streaming) Modifier.streamingWaterEdge() else Modifier),
        color = color,
        style = style,
    )
}

private const val STREAMING_CHARS_PER_SECOND = 120f
private const val CATCH_UP_CHARS_PER_SECOND = 320f
private const val CATCH_UP_FACTOR = 8f
private const val MAX_CATCH_UP_CHARS_PER_SECOND = 1_800f
private const val MAX_FRAME_SECONDS = 0.05f
private const val MAX_EDGE_FRACTION = 0.45f
