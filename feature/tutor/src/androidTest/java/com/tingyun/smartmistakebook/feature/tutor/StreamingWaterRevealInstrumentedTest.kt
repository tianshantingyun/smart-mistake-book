package com.tingyun.smartmistakebook.feature.tutor

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tingyun.smartmistakebook.core.ui.LocalClaudeMotionEnabled
import com.tingyun.smartmistakebook.core.ui.ThinkingCollapsibleCard
import com.tingyun.smartmistakebook.core.ui.TutorStreamingReply
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamingWaterRevealInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun thinkingTailRevealsWithTheStreamingWaterLevel() {
        val text = buildString {
            repeat(80) { index -> append("思考第${index}段。\n") }
            append("THINKING-TAIL")
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalClaudeMotionEnabled provides false) {
                MaterialTheme {
                    ThinkingCollapsibleCard(
                        thinkingMarkdown = text,
                        thinking = true,
                        stateKey = "streaming-thinking-test",
                    )
                }
            }
        }

        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()

        compose.onNodeWithText("THINKING-TAIL", substring = true, useUnmergedTree = true)
            .assertExists()
    }

    @Test
    fun answerTailRevealsWithTheStreamingWaterLevel() {
        val text = buildString {
            repeat(80) { index -> append("第${index}段讲解。\n\n") }
            append("ANSWER-TAIL")
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalClaudeMotionEnabled provides false) {
                MaterialTheme {
                    TutorStreamingReply(markdown = text)
                }
            }
        }

        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()

        compose.onNodeWithText("ANSWER-TAIL", substring = true, useUnmergedTree = true)
            .assertExists()
    }
}
