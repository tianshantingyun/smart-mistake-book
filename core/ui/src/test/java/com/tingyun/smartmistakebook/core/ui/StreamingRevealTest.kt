package com.tingyun.smartmistakebook.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingRevealTest {

    @Test
    fun revealNeverOvershootsOrGoesBackwards() {
        var current = 0f
        val target = 240
        repeat(500) {
            current = advanceStreamingReveal(
                current = current,
                target = target,
                dtSeconds = 1f / 60f,
                streaming = true,
            )
            assertTrue("reveal must stay non-negative", current >= 0f)
            assertTrue("reveal must not pass the target", current <= target)
        }
        assertEquals(target.toFloat(), current, 0.001f)
    }

    @Test
    fun aShrunkenTargetClampsImmediately() {
        val next = advanceStreamingReveal(
            current = 900f,
            target = 120,
            dtSeconds = 1f / 60f,
            streaming = true,
        )

        assertEquals(120f, next, 0.001f)
    }

    @Test
    fun aLargeBacklogHasABoundedCatchUpSpeed() {
        val next = advanceStreamingReveal(
            current = 0f,
            target = 20_000,
            dtSeconds = 1f / 60f,
            streaming = true,
        )

        // 120 base + 1800 cap; one frame must stay near ~30 chars, not dump the whole backlog.
        assertTrue("one frame revealed too much: $next", next in 1f..40f)
    }

    @Test
    fun dtIsClampedSoAStalledFrameCannotJumpTheWholeText() {
        val next = advanceStreamingReveal(
            current = 0f,
            target = 10_000,
            dtSeconds = 5f,
            streaming = true,
        )

        assertTrue("a long frame must not bypass the per-frame catch-up bound: $next", next <= 100f)
    }
}
