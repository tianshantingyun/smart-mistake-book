package com.tingyun.smartmistakebook.feature.tutor

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

/**
 * 2026-12: a completed tutor reply longer than 8,000 characters must render its
 * tail. The old path routed >8k to SafeMarkdownText, which did `take(8000)` and
 * silently dropped the rest.
 */
class TutorLongMessageInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun longReplyRendersItsTail() {
        val text = buildString {
            repeat(1_200) { index -> append("第${index}段：这是一段完整讲解。\n\n") }
            append("TAIL-END")
        }

        compose.setContent {
            MaterialTheme {
                TutorPrompt(text = text)
            }
        }

        compose.onNodeWithText("TAIL-END", substring = true, useUnmergedTree = true)
            .assertExists()    }
}
