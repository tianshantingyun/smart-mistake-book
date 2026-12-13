package com.tingyun.smartmistakebook.core.domain

import com.tingyun.smartmistakebook.core.model.TutorChatHistoryEntry

/**
 * Whole-exchange windowing for tutor prior history, shared by the session
 * (Respond) and lobby routes.
 *
 * 2026-12: the client no longer drops or summarizes older exchanges. A character
 * budget here silently hid the model's own earlier explanations and made long
 * conversations look like the reply was cut. Every exchange is passed through;
 * the provider/model context window is the only real limit. Per-string safety
 * still lives on [TutorChatHistoryEntry] (OOM guard only).
 */
object TutorHistoryBudget {

    /**
     * All exchanges in chronological order, ready to hand to a tutor input's
     * `priorMessages`. No count or aggregate-character window is applied.
     */
    fun bounded(entries: List<TutorChatHistoryEntry>): List<TutorChatHistoryEntry> = entries
}
