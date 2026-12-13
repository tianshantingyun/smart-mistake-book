package com.tingyun.smartmistakebook.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tingyun.smartmistakebook.core.model.takeBudgetChars
import kotlin.math.roundToInt

internal fun tutorStreamingDisplayText(markdown: String): String {
    // 快速路径：绝大多数正文没有配图/思考题标记。旧的实现每帧为每个块新建 commonmark
    // Parser，正常正文也跟着全量解析；这里先把不需要解析的文本直接返回。
    if (!markdown.contains("[[figure:") && !markdown.contains("[[question]]")) return markdown
    val blocks = parseTutorMessageDocument(markdown)
    if (blocks.none { it is TutorMessageBlock.Figure || it == TutorMessageBlock.Question }) return markdown
    return blocks.joinToString("\n\n") { block ->
        when (block) {
            is TutorMessageBlock.Markdown -> block.text
            is TutorMessageBlock.Figure -> "正在准备配图…"
            TutorMessageBlock.Question -> "正在准备思考题…"
        }
    }
}

/**
 * 生成中的回答正文：逐 token 增长时，已完成的块走完整渲染（markdown + 公式），尾块走宽容
 * 纯文本。
 *
 * 尾块宽容是必须的：流式过程中随时可能停在未闭合的 `**`、`$$` 或代码围栏中间，直接交给完整
 * 渲染管线会在每一帧闪出一次解析噪声；而等它闭合再整体重排又会让学生看到"跳变"。已完成块用
 * [key] 固定，字符串不再变化，Compose 可以直接跳过它们的重组。
 *
 * **柔和水位揭示（批次 52 后续）**：揭示水位由 [rememberStreamingReveal] 按帧连续推进，
 * 不再以整段 markdown 为 key 重启协程；上游 120ms 的成串增量只更新目标长度，学生看到的是
 * 一条连续的水位线，而不是"冲刺—停顿—冲刺"。
 */
@Composable
fun TutorStreamingReply(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val revealed = rememberStreamingReveal(
        target = markdown.length,
        streaming = true,
    )
    val shown = remember(markdown, revealed) {
        markdown.takeBudgetChars(revealed.roundToInt().coerceIn(0, markdown.length))
    }
    val blocks = remember(shown) { splitStreamingBlocks(shown) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        blocks.completed.forEachIndexed { index, block ->
            key(index) {
                val display = remember(block) { tutorStreamingDisplayText(block) }
                TutorReplyMarkdown(display)
            }
        }
        if (blocks.tail.isNotBlank()) {
            val tail = remember(blocks.tail) { tutorStreamingDisplayText(blocks.tail) }
            Text(
                text = tail,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tutor_streaming_tail")
                    .streamingWaterEdge(),
                color = Ink,
                style = TutorMarkdownTokens.body,
            )
        }
    }
}
