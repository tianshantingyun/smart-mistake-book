package com.tingyun.smartmistakebook.core.domain

import com.tingyun.smartmistakebook.core.model.TutorChatHistoryEntry

/**
 * 长对话的上下文装配：**所有轮次原样带上**。
 *
 * 2026-12：删除了"装不下就压成摘要"的客户端预算。摘要本身还要再截一次学生 80 字/
 * 助教 160 字，长会话里模型看到的仍是残缺的前文；真正能装多少由 Provider/模型的
 * 上下文窗口决定，客户端不再替它裁剪。
 */
object TutorContextComposer {

    /**
     * 装配入口（轮次源）：讲题会话侧的上下文来自模型任务快照，它已经是一轮一轮的形状。
     */
    fun compose(entries: List<TutorChatHistoryEntry>): TutorContextWindow =
        TutorContextWindow(recent = entries, digest = null, droppedExchanges = 0)

    /**
     * 装配入口（消息源）：大厅的上下文来自 `tutor_message` 消息行。
     *
     * 两个表面在这里合成一个入口：它们存的东西不同（消息行 / 任务快照），但"模型能看到什么"
     * 只有一个答案——同一个 [compose] 名字、同一份规则。
     */
    @JvmName("composeMessages")
    fun compose(messages: List<TutorMessage>): TutorContextWindow = compose(messages.toTutorChatExchanges())
}

/**
 * 消息行 → 未裁剪的整轮列表：每一条学生消息与紧随其后那条**已成功**的助教回复配成一整轮。
 *
 * 刻意不裁剪：装配器要拿到未裁剪的列表，才能把被挤出原样窗口的轮次压成摘要；先裁剪再摘要
 * 就等于让它们无声消失，那正是要修的失败（见 [TutorContextComposer.compose]）。
 */
fun List<TutorMessage>.toTutorChatExchanges(): List<TutorChatHistoryEntry> {
    val entries = mutableListOf<TutorChatHistoryEntry>()
    var pendingStudent: TutorMessage? = null
    sortedBy { it.ordinal }.forEach { message ->
        when (message.role) {
            TutorMessageRole.STUDENT -> pendingStudent = message
            TutorMessageRole.ASSISTANT -> {
                pendingStudent?.let { student ->
                    if (message.status == TutorMessageStatus.SUCCEEDED) {
                        entries += TutorChatHistoryEntry(
                            studentMessage = student.bodyMarkdown,
                            assistantMarkdown = message.bodyMarkdown,
                        )
                    }
                }
                pendingStudent = null
            }
            TutorMessageRole.LOCAL_EVENT -> Unit
        }
    }
    return entries
}

/** 装配结果：原样保留的全部轮次。`digest` 仅保留给旧快照兼容，当前恒为 null。 */
data class TutorContextWindow(
    val recent: List<TutorChatHistoryEntry>,
    val digest: String?,
    val droppedExchanges: Int,
) {
    init {
        require(droppedExchanges >= 0) { "Dropped exchange count must not be negative" }
        require(digest == null || droppedExchanges > 0) {
            "A digest without dropped exchanges would claim content was summarized that is still verbatim"
        }
    }
}
