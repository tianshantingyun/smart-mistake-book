package com.tingyun.smartmistakebook.core.ui

import com.tingyun.smartmistakebook.core.ui.ClaudeDisclosure as AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/**
 * 思考链折叠卡：AI 气泡内正文上方，默认折叠（学生先看讲解，不被推理过程剧透）。
 * 教育语境 = “过程透明”，灰阶（InkMuted/InkSecondary）与正文（Ink）主次分明，不抢讲解。
 */

/** 折叠卡的显示判定（纯函数，便于单测）：有思考文本，或正处于思考中占位态。 */
internal fun shouldShowThinkingCard(thinkingMarkdown: String?, thinking: Boolean): Boolean =
    thinking || !thinkingMarkdown.isNullOrBlank()

@Composable
fun ThinkingCollapsibleCard(
    thinkingMarkdown: String?,
    modifier: Modifier = Modifier,
    thinking: Boolean = false,
    color: Color = InkSecondary,
    /**
     * 展开状态的稳定身份。不要传会随文本增长的 key（旧实现传 hashCode，每个 token 都会把
     * 用户手动收起的状态重置回 thinking）。
     */
    stateKey: Any? = null,
) {
    if (!shouldShowThinkingCard(thinkingMarkdown, thinking)) return

    // 生成中自动展开：学生实时看到思考与工具调用的流式过程；答案落地后自动收起成一组。
    // 同一列表里每一张卡都有独立状态：用稳定的卡身份（live 卡固定串 / 消息 testTag）而不是
    // 会随文本变化的 hashCode。
    var expanded by rememberSaveable(stateKey ?: "thinking") { mutableStateOf(thinking) }
    LaunchedEffect(thinking) {
        expanded = thinking
    }
    val thinkingBody = thinkingMarkdown?.takeIf { it.isNotBlank() }
    Column(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                // B2：折叠头是**按钮**，不是一段能点的文字——读屏要能听到"按钮"、能听到
                // 展开/收起的状态、能听到点下去会发生什么。视觉一动不动（学生看不出差别）。
                .claudeInteractiveRow(
                    onClick = { expanded = !expanded },
                    onClickLabel = if (expanded) "收起思考过程" else "展开思考过程",
                )
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .fillMaxWidth()
                .defaultMinSize(minHeight = 32.dp)
                .padding(horizontal = 12.dp, vertical = 0.dp),
        ) {
            if (thinking) {
                ClaudeQuietDots()
            } else {
                Box(Modifier.size(6.dp).background(JadeActive, CircleShape))
            }
            Text(
                text = if (thinking) {
                    "正在思考…"
                } else if (expanded) {
                    "已展示思考过程"
                } else {
                    "已思考"
                },
                color = color,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = if (expanded) "收起思考过程" else "展开思考过程",
                tint = color,
                modifier = Modifier.size(16.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded && thinkingBody != null,
        ) {
            Column {
            PaperDivider(color = Divider)
            if (thinking) {
                // 流式思考链是纯文本的连续水位 + 水边渐隐；不再每个 token 重跑完整 Markdown。
                // 未闭合的 ** / $ 不会先以字面量出现再变样式，也不会每帧重建整段 AnnotatedString。
                StreamingRevealText(
                    text = thinkingBody.orEmpty(),
                    streaming = true,
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                )
            } else {
                // 思考结束：完整 Markdown 只解析这一次。
                SafeMarkdownText(
                    markdown = thinkingBody.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                )
            }
            }
        }
    }
}
