package com.tingyun.smartmistakebook.core.data.study

import com.tingyun.smartmistakebook.core.database.CommitProblemDraftCommand
import com.tingyun.smartmistakebook.core.database.CommitTutorSessionCommand
import com.tingyun.smartmistakebook.core.database.KnowledgeNodeSeedRecord
import com.tingyun.smartmistakebook.core.database.KnowledgeSearchFeatureExtractor
import com.tingyun.smartmistakebook.core.database.KnowledgeTeachingMaterialRecord
import com.tingyun.smartmistakebook.core.database.MAX_KNOWLEDGE_RECALL_CANDIDATES
import com.tingyun.smartmistakebook.core.database.StudyDatabasePort
import com.tingyun.smartmistakebook.core.database.LibraryCatalogRow
import com.tingyun.smartmistakebook.core.database.ProblemDraftRecord
import com.tingyun.smartmistakebook.core.database.port.MasteryAggregateRecord
import com.tingyun.smartmistakebook.core.database.port.SubjectMasteryRecord
import com.tingyun.smartmistakebook.core.database.TutorMessageRecord
import com.tingyun.smartmistakebook.core.database.TutorTurnResponseRecord
import com.tingyun.smartmistakebook.core.data.model.FIGURE_METHOD_UNAVAILABLE
import com.tingyun.smartmistakebook.core.data.model.JS_FIGURE_UNAVAILABLE_SUMMARY
import com.tingyun.smartmistakebook.core.data.visual.UNATTRIBUTED_DIAGNOSTIC_PREFIX
import com.tingyun.smartmistakebook.core.data.model.TutorFigureGenerator
import com.tingyun.smartmistakebook.core.data.model.TutorFigureInspector
import com.tingyun.smartmistakebook.core.data.model.TutorFigureRequest
import com.tingyun.smartmistakebook.core.data.model.TutorFigureResult
import com.tingyun.smartmistakebook.core.data.model.TutorFigureStatus
import com.tingyun.smartmistakebook.core.data.model.runTutorJavascript
import com.tingyun.smartmistakebook.core.domain.TutorLocalActionCommand
import com.tingyun.smartmistakebook.core.domain.TutorLocalActionContext
import com.tingyun.smartmistakebook.core.domain.TutorLocalActionExecutor
import com.tingyun.smartmistakebook.core.domain.VisualExecutionEngine
import com.tingyun.smartmistakebook.core.domain.MasteryEstimateMath
import com.tingyun.smartmistakebook.core.domain.MasteryWriteGate
import com.tingyun.smartmistakebook.core.domain.tutorSessionObjectiveRecord
import com.tingyun.smartmistakebook.core.model.CapturedQuestionDocumentValidator
import com.tingyun.smartmistakebook.core.model.FigureGenerationMethod
import com.tingyun.smartmistakebook.core.model.FigureGenerationPurpose
import com.tingyun.smartmistakebook.core.model.FigureGenerationStatus
import com.tingyun.smartmistakebook.core.model.FigureImageOperation
import com.tingyun.smartmistakebook.core.model.KnowledgeAnchorClass
import com.tingyun.smartmistakebook.core.model.TeachingAdvisoryRecord
import com.tingyun.smartmistakebook.core.model.TutorAdvisoryKind
import com.tingyun.smartmistakebook.core.model.TutorAdvisoryScope
import com.tingyun.smartmistakebook.core.model.TutorDifficultyTier
import com.tingyun.smartmistakebook.core.model.TutorEvidenceDirection
import com.tingyun.smartmistakebook.core.model.TutorEvidenceRecency
import com.tingyun.smartmistakebook.core.model.TutorFigureKind
import com.tingyun.smartmistakebook.core.model.TutorKnowledgeCode
import com.tingyun.smartmistakebook.core.model.TutorKnowledgeCodeRole
import com.tingyun.smartmistakebook.core.model.TutorLobbyLocalActionOutcome
import com.tingyun.smartmistakebook.core.model.ModelEgressAssetGrant
import com.tingyun.smartmistakebook.core.model.QuestionDocument
import com.tingyun.smartmistakebook.core.model.ContentBlock
import com.tingyun.smartmistakebook.core.model.TutorToolCall
import com.tingyun.smartmistakebook.core.model.TutorToolFigureTrace
import com.tingyun.smartmistakebook.core.model.TutorToolName
import com.tingyun.smartmistakebook.core.model.TutorToolOutcome
import com.tingyun.smartmistakebook.core.model.TutorAgentQuestion
import com.tingyun.smartmistakebook.core.model.TutorToolRoundResult
import com.tingyun.smartmistakebook.core.model.defaultImageOperation
import com.tingyun.smartmistakebook.core.model.figureGenerationPurpose
import com.tingyun.smartmistakebook.core.model.visualRole
import com.tingyun.smartmistakebook.core.domain.KnowledgeBaseAvailability
import com.tingyun.smartmistakebook.core.domain.isReady
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `tutor_message.role` value produced by `TutorConversationDao` for the
 * student's own turn. Only these rows count as "学生原话" when verifying
 * evidence anchors — assistant text is the model's own output and cannot
 * corroborate its own claims.
 */
private const val STUDENT_MESSAGE_ROLE = "STUDENT"

/**
 * How many knowledge nodes the keyword search may resolve in one focused
 * `MASTERY_READ`. This bounds *resolution*, not the answer: a wider net only
 * wastes budget on looser matches, since every resolved node has to fit the
 * result budget anyway.
 */
private const val MASTERY_FOCUS_RESOLUTION_LIMIT = 24

/** KNOWLEDGE_CATALOG_READ：一次最多返回的节点数（模型只需要挑 1..8 个写侧目标）。 */
private const val MAX_CATALOG_READ_HITS = 8
private const val MAX_CATALOG_QUERY_CHARS = 160

/**
 * Characters held back from the result budget so the truncation note itself
 * always fits. A note that got cut off would leave the model reading a partial
 * list as if it were complete — the failure the note exists to prevent.
 */
private const val TRUNCATION_NOTE_RESERVE_CHARS = 240

/** 可作为安全截断点的句界：句号与分号（R4 的范围/区分句以它们收尾）。 */
private const val SAFE_SENTENCE_BOUNDARIES = "。；"

/**
 * 截断 markdown 文本到 [limit] 个字符，但**不制造错误的语义**
 * （`docs/research/2026-10-26-kb-usage-surface-audit.md` R3/R4）：
 *
 * 1. 切口落在数学公式（`$$...$$`、`$...$`、`\(...\)`、`\[...\]`）内部时，退到公式起点，
 *    整段公式下沉——模型看到的公式要么完整，要么不出现（R3：切断 `$...$` 会把语法损坏的
 *    数学表达式交给模型）。
 * 2. 否则退到 [limit] 之前、且不在任何公式内部的最后一个句号/分号，保留完整句子，半句
 *    整句下沉（R4：`take(80)` 把范围/区分句切成半句，模型无法判断边界）。
 * 3. 两者都没有安全点（例：公式从第 0 个字符开始）时原样回退 `take(limit)`，保持旧行为。
 *
 * 纯函数：不改写、不 trim、不加省略号——结果形态仍由调用方的预算常量决定。
 */
internal fun safeTruncateMarkdown(text: String, limit: Int): String {
    if (limit <= 0) return ""
    if (text.length <= limit) return text
    val spans = mathSpans(text)
    val enclosing = spans.firstOrNull { limit > it.first && limit < it.last + 1 }
    if (enclosing != null) {
        val formulaStart = enclosing.first
        // 公式从第 0 个字符开始（前面没有任何可展示前缀）：没有安全点，回退旧行为。
        if (formulaStart <= 0) return text.take(limit)
        return text.substring(0, formulaStart)
    }
    val sentenceEnd = (limit - 1 downTo 0).firstOrNull { index ->
        text[index] in SAFE_SENTENCE_BOUNDARIES && spans.none { index in it }
    }
    return if (sentenceEnd != null) text.substring(0, sentenceEnd + 1) else text.take(limit)
}

/**
 * 把 `\r\n` / `\r` / `\n` 各归一成**一个半角空格**，其余字符不动。
 *
 * KNOWLEDGE_READ 要求每节点恰好一条物理行（12% 的材料正文含真实换行）；必须先归一、再走
 * [safeTruncateMarkdown]，否则 120 字的切口会把换行留在行内。
 */
private fun flattenLineBreaks(text: String): String =
    text.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')

/** [text] 里所有数学公式的区间（`start until endExclusive`），未闭合的公式延伸到文本末尾。 */
private fun mathSpans(text: String): List<IntRange> {
    val spans = ArrayList<IntRange>()
    var index = 0
    while (index < text.length) {
        val open: String
        val close: String
        when {
            text.startsWith("$$", index) -> {
                open = "$$"
                close = "$$"
            }
            text[index] == '$' && !text.isEscapedAt(index) -> {
                open = "$"
                close = "$"
            }
            text.startsWith("\\(", index) && !text.isEscapedAt(index) -> {
                open = "\\("
                close = "\\)"
            }
            text.startsWith("\\[", index) && !text.isEscapedAt(index) -> {
                open = "\\["
                close = "\\]"
            }
            else -> {
                index++
                continue
            }
        }
        val closeAt = text.indexOfUnescaped(close, index + open.length)
        val endExclusive = if (closeAt < 0) text.length else closeAt + close.length
        spans += index until endExclusive
        index = endExclusive
    }
    return spans
}

/** [index] 前面的反斜杠个数为奇数 = 该字符被转义（`\$` 不是公式定界符）。 */
private fun String.isEscapedAt(index: Int): Boolean {
    var backslashes = 0
    var cursor = index - 1
    while (cursor >= 0 && this[cursor] == '\\') {
        backslashes++
        cursor--
    }
    return backslashes % 2 == 1
}

private fun String.indexOfUnescaped(needle: String, from: Int): Int {
    var index = from
    while (index <= length - needle.length) {
        if (startsWith(needle, index) && !isEscapedAt(index)) return index
        index++
    }
    return -1
}

/**
 * 一次工具执行的本地结果：**模型可见的**那半（[outcome]）与**只在本地用的**那半（[resultCount]）。
 *
 * 为什么分成两个字段而不是塞进 [TutorToolOutcome]：outcome 是模型输入的一部分
 * （工具轮结果会随下一轮 prompt 走，参与 `ModelTaskFingerprint`），新增字段就要动模型输入的
 * 指纹；而"这次拿到了几行"只是学生那行小字要用的东西（B1 的痕迹），模型根本不需要它。
 * 分成两半之后，模型可见的形状与指纹一个字节都没变。
 */
internal data class TutorToolExecution(
    val outcome: TutorToolOutcome,
    /**
     * 这次拿到的结果条数（行/节点）。`0` 是有意义的取值（查了、没有匹配：B4 的"无可读范围"），
     * null = 该调用不产出行集（写工具，或被拒而根本没执行）。
     */
    val resultCount: Int? = null,
    /**
     * A2（4B）：GENERATE_FIGURE 这一条的生图事实（资产 id/kind/模型/是否本次出网）。
     * 与 [resultCount] 同一条纪律：只在本地进痕迹（消息行的 tool_trace_json），
     * 不进模型可见字段、不碰模型输入指纹。其它工具为 null。
     */
    val figure: TutorToolFigureTrace? = null,
    /**
     * B3-3（4B）：这次调用**在本地留痕的错题条目 id**（`NOTEBOOK_READ` 检索到的条目，
     * 按结果顺序、去重）。导出 sheet 的候选题目就来自它——模型"选出"的过程即其检索并展示的
     * 过程，本地把那次检索的事实留一份；模型给出的 id 永远不是来源。
     *
     * 与 [resultCount] 同一条纪律：只在本地，不进模型可见字段、不碰模型输入指纹。
     */
    val problemEntryIds: List<String> = emptyList(),
    /** SELECT_QUESTION 选中的真实题目；仓库把它折进下一轮的 agent context。 */
    val selectedQuestion: TutorAgentQuestion? = null,
    /** READ_FIGURE 实际读到的图片 grant；下一轮随 agentContext.feedbackImages 出网。 */
    val feedbackImage: com.tingyun.smartmistakebook.core.model.ModelEgressAssetGrant? = null,
    /** RUN_JAVASCRIPT 内部嵌套读取到的图片 grant（可能多张）；同样进下一轮上下文。 */
    val feedbackImages: List<com.tingyun.smartmistakebook.core.model.ModelEgressAssetGrant> = emptyList(),
    /** RUN_JAVASCRIPT 内部嵌套 GENERATE_FIGURE 产出的图 id（可能多张）。 */
    val figureIds: List<String> = emptyList(),
    /** RUN_JAVASCRIPT 完成后应持久化的状态；null = 本次没有更新状态。 */
    val javascriptState: String? = null,
    /** 本轮真实结果里出现的科目（NOTEBOOK_READ 的行科目），用于下一轮补全大厅上下文。 */
    val subjects: List<String> = emptyList(),
    /** APP_CONTEXT 明确选择的科目；下一轮用于 KNOWLEDGE_READ/MASTERY_READ。 */
    val selectedSubject: String? = null,
)

/**
 * Executes locally authorized read tools for the tutor tool loop
 * (spec model-intent-routing §2/§4). Every outcome is a capped markdown
 * digest — the model never sees raw rows, and failures become error
 * outcomes instead of exceptions so the loop can continue.
 */
internal class RoomTutorToolRunner(
    private val port: StudyDatabasePort,
    /**
     * 知识能力就绪位（D-Q3）：只有 KNOWLEDGE_READ 读它。内容还在后台就位时，
     * 回"还在准备"而不是"没有匹配的知识点"——后者把"还没好"说成了"没有"。
     */
    private val knowledgeBaseAvailability: StateFlow<KnowledgeBaseAvailability>,
    /**
     * A1 生图执行缝（4B）：null = 本装配没有生图通道（测试直调/未配置）。生产由 app 经
     * `ModelTaskRepositoryFactory` 注入 `TutorFigureGeneratorFactory` 的产物；
     * null 时 `GENERATE_FIGURE` 回 fail-closed 的"不可用"结果，**不**假装生成成功。
     */
    private val figureGenerator: TutorFigureGenerator? = null,
    /**
     * 通用 JavaScript 宿主：RUN_JAVASCRIPT 与 JS 生图共用同一个隔离引擎。
     * null = 本装配没有引擎，工具回 fail-closed 的不可用结果。
     */
    private val visualEngine: VisualExecutionEngine? = null,
    /** 本地动作执行器：JS 里的 agent.callAction 与自主动作共用同一持久执行器。 */
    private val localActionExecutor: TutorLocalActionExecutor? = null,
    /** READ_FIGURE 的像素检查器：返回有界像素统计与真实的图像 grant。 */
    private val figureInspector: TutorFigureInspector? = null,
    private val javascriptStateStore: com.tingyun.smartmistakebook.core.domain.TutorJavascriptStateStore? = null,
    /** 大工具结果的本地工件存储；null = 旧装配，只能走有界压缩预览。 */
    private val resultStore: com.tingyun.smartmistakebook.core.domain.TutorToolResultStore? = null,
    /**
     * 已审知识目录检索（KNOWLEDGE_CATALOG_READ）：返回命中节点的精确身份。
     * null = 本装配没有目录（测试直调/未接线），工具回可见的"目录未就绪"结果，
     * 不给模型编造 nodeId@taxonomyVersion 的机会。
     */
    private val catalogSearch: (suspend (String) -> List<com.tingyun.smartmistakebook.core.model.CatalogHit>)? = null,
) {
    /** D-M M4：两条证据写通道的唯一写入口（本执行器只提供讲题通道的语义输入）。 */
    private val evidenceWriter = KnowledgeEvidenceWriter(port)

    /** 观测面：工具环协议测试断言执行器确实被调用。 */
    var executedCallCount: Int = 0
        private set

    /** Student context the tools need; lobby sessions have no subject. */
    data class Context(
        val subject: String?,
        val learnerId: String = "learner:local",
        val conversationId: String? = null,
        /**
         * The tutor session id (bare, not the prefixed conversation anchor).
         * NOTEBOOK_WRITE needs it to resolve the capture draft: a tutor session's
         * sessionId differs from its draftId, so the write path goes
         * sessionId -> readTutorSession -> draftId -> readProblemDraft(draftId).
         */
        val tutorSessionId: String? = null,
        /**
         * 当前教学轮次（`TutorRespondInput.cycleOrdinal`）。MASTERY_UPDATE 的
         * 客观交叉核对只数**本轮**的检查题作答：`restartCycle` 会在同一题上开新一轮
         * 重教，上一轮的答错正是重教的理由，永久计入会让门不可达。
         */
        val cycleOrdinal: Int = 1,
        /**
         * Namespace for deterministic evidence ids (the model-task requestId).
         * Null keeps the legacy nanoTime fallback for direct/test callers;
         * the tool loop always supplies it so a retried MASTERY_UPDATE is
         * idempotent instead of appending duplicate evidence.
         */
        val evidenceIdNamespace: String? = null,
        /**
         * Real-time attention factor for the current tutoring session
         * (research tutor-evidence-gate §2): [MasteryWriteGate] rejects a
         * write below its floor. Defaults to fully-attentive when the UI
         * collection channel is not wired.
         */
        val attentionFactor: Double = 1.0,
        /**
         * Whether this call may use the extended result budget.
         *
         * The round-level rule ("at most one extended result per round") lives in
         * the repository, because that is the only place that can see a round's
         * sibling calls; it passes the verdict down here. Defaults to allowed so
         * a direct caller asking for the larger budget gets it — the guard exists
         * to stop three oversized results stacking into one prompt, not to make
         * the request silently do nothing.
         */
        val allowsExtendedResult: Boolean = true,
        /**
         * 本轮披露集合是否覆盖**候选菜单**（
         * [com.tingyun.smartmistakebook.core.model.ModelTaskInput.disclosesQuestionCandidates]）：
         * 决定 `NOTEBOOK_READ` 的产出形态。
         *
         * 覆盖时（学生本轮显式带题 / 本地检索到候选）别的题的标题与科目属于**已披露**的
         * `RELATED_QUESTION_CANDIDATES`，逐条点名是被许可的能力；不覆盖时（无题轮、或本轮没有
         * 菜单）它们属于清单里**列为禁止**的类目，结果只给条数与检索词。
         *
         * 默认 false 是 fail-closed：直调者没说是哪一档就不列别的题。
         */
        val roundDisclosesQuestionCandidates: Boolean = false,
        /**
         * 会话代号注册表（单一代号通道，D5）：
         * - KNOWLEDGE_READ 对新发现节点追加披露（分配/复用代号），输出只给代号+名称+边界+
         *   材料《标题》与正文节选，原始 id 不进结果文本；
         * - MASTERY_UPDATE 的 `terms[0]` 是代号，由此解析回原始 id 后才进门（anchor_class
         *   按角色机械确立，非 CONFIRMED 的权重减半在写入时施加）。
         * null = 直调/无会话（大厅）：KNOWLEDGE_READ 无代号可发（回退序号形态），
         * MASTERY_UPDATE 没有可写的目标 → **空范围**（ok=true + "本轮无可写目标"，K2a）。
         */
        val knowledgeCodeRegistry: TutorKnowledgeCodeRegistry? = null,
        val selectedQuestion: TutorAgentQuestion? = null,
        /** Host-resolved context for APP_CONTEXT / SELECT_QUESTION / READ_FIGURE / RUN_JAVASCRIPT. */
        val agentContext: com.tingyun.smartmistakebook.core.model.TutorAgentContext? = null,
        /** Plan/Respond 的当前题面（没有草稿时仍能证明"有当前题"）。 */
        val currentQuestionDocument: QuestionDocument? = null,
        val allowsLocalExplanationWithoutSavedQuestion: Boolean = false,
        /** 本轮学生附图（规范资产 id）；JS 内 callAction(SAVE_TO_NOTEBOOK) 也用它。 */
        val attachedImageAssetIds: List<String> = emptyList(),
        val allowJavascriptHostCalls: Boolean = true,
        val readableFigureIds: Set<String>? = null,
        val allowGeneratedFigureFeedback: Boolean = true,
    ) {
        init {
            require(attentionFactor in 0.0..1.0) { "Attention factor must be in 0..1" }
            require(cycleOrdinal > 0) { "Tutor cycle ordinal must be positive" }
        }
    }

    suspend fun run(call: TutorToolCall, context: Context): TutorToolOutcome =
        runTraced(call, context).outcome

    /**
     * 与 [run] 同一件事，另外把**只在本地存在**的结果条数带出来（B1 的痕迹用它）。
     *
     * 无范围时的形态是**裁定过的**（K2a / spec §3.1）：读工具返回"本轮无可读范围"、写工具返回
     * "无可写目标"，**都是 ok=true**——不报错、不消耗额外预算。消灭的失败是"无题轮每个工具都
     * 注定失败"：模型被教导的是"调用=失败"，于是下一轮换着法再试，白烧派遣预算（台账 D-K2 ②）。
     */
    suspend fun runTraced(call: TutorToolCall, context: Context): TutorToolExecution {
        executedCallCount += 1
        return try {
        when (call.tool) {
            TutorToolName.KNOWLEDGE_READ -> {
                val subject = context.subject
                if (subject.isNullOrBlank()) {
                    emptyScopeRead(
                        tool = call.tool,
                        what = "这个知识点",
                    )
                } else {
                    knowledgeRead(subject, call.terms, context)
                }
            }
            TutorToolName.KNOWLEDGE_CATALOG_READ -> knowledgeCatalogRead(call, context)
            TutorToolName.NOTEBOOK_READ -> notebookRead(call)
            TutorToolName.MASTERY_READ -> masteryRead(call, context, context.allowsExtendedResult)
            TutorToolName.MASTERY_UPDATE -> masteryUpdate(call, context)
            TutorToolName.NOTEBOOK_WRITE -> notebookWrite(context)
            TutorToolName.ADVISORY_READ -> advisoryRead(call, context)
            TutorToolName.ADVISORY_WRITE -> advisoryWrite(call, context)
            TutorToolName.GENERATE_FIGURE -> generateFigure(call, context)
            TutorToolName.APP_CONTEXT -> appContext(call, context)
            TutorToolName.SELECT_QUESTION -> selectQuestion(call, context)
            TutorToolName.READ_FIGURE -> readFigure(call, context)
            TutorToolName.RUN_JAVASCRIPT -> runJavascript(call, context)
            TutorToolName.READ_RESULT -> readToolResult(call, context)
            TutorToolName.REVIEW_PLAN_READ -> reviewPlanRead(call, context)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // 用户仍只看到一句可重试的话；日志补上工具与异常类，避免同类失败每次都要靠猜。
        android.util.Log.w(
            "SmartMistakeBook",
            "Tutor tool ${call.tool} failed: ${failure.javaClass.name}",
        )
        TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = call.tool,
                ok = false,
                summaryMarkdown = "查询没有完成，可以换个说法再试。",
                errorKind = "failed",
            ),
        )
    }
    }

    /**
     * 无范围读（K2a）：ok=true + "本轮无可读范围"。
     *
     * [resultCount] = 0 是刻意的：它让痕迹那一行说"本轮无可读范围"而不是"0 条"（B4 的话术），
     * 也让 [TutorToolTraceEntry] 的不变量（被拒才没有条数）在空范围上仍然成立。
     */
    private fun emptyScopeRead(tool: TutorToolName, what: String): TutorToolExecution =
        TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = tool,
                ok = true,
                summaryMarkdown = "本轮无可读范围：这次对话还没有科目上下文，读不到$what。" +
                    "不必重复查询，直接回答学生的问题。",
            ),
            resultCount = 0,
        )

    /**
     * 无范围写（K2a）：ok=true + "无可写目标"——**仍不写**，只是把"没有可写的目标"如实说出来
     * 而不是报错。写不写由本地门决定，与这句话无关。
     */
    private fun emptyScopeWrite(tool: TutorToolName, reason: String): TutorToolExecution =
        TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = tool,
                ok = true,
                summaryMarkdown = "本轮无可写目标：$reason。不必重复尝试，直接回答学生的问题。",
            ),
        )

    /**
     * 读知识点（KNOWLEDGE_READ）：检索 → 返回**代号 + 名称 + 边界（≤80 字）+ 绑定材料
     * 《标题》与正文节选（≤120 字）**。整条结果按 [TutorToolOutcome.MAX_TOOL_RESULT_CHARS]
     * 逐行裁剪；预算不足时先缩节选、缩不下才丢行，并注明裁剪计数。
     *
     * 路由 = **A2：金标/设备融合臂同构的 B512 融合**（`limit = MAX_KNOWLEDGE_RECALL_CANDIDATES`
     * + 原始题面给稠密腿，`RoomKnowledgeBaseStore` 在 512 候选域内重排），**查询后立刻
     * `.take([KNOWLEDGE_READ_NODE_LIMIT])`**——512 只决定稠密腿能重排多大的域，渲染与取材料
     * 仍只碰前 5 个节点，绝不把整个候选域塞进工具结果/prompt。
     *
     * 为什么是这条路（2026-10-21 A2）：设备真 SQL 实测 B5 纯词面主集 Recall@5 = 0.6444，
     * 而金标判的融合路由 = 0.7752（129 条，`GoldenRetrievalInstrumentedTest`）；此前生产学生
     * 走 B5，判得好的那条路由只有判官在走。改为 512 深度后生产与判官**逐字同构**（同一
     * `readSubjectKnowledgeRecallCandidates(limit=512, queryText=题面)` → 取前 5）。
     * 2026-09-22 回滚的是"B512→A 路精排"（p95 663ms、主集 0.3444），不是本形状：这里
     * 不引入 A 路 select，返回形态与条数仍是原 top-5。
     *
     * 单一代号通道（D5，关审计断链 E-03）：此前只回"名字+边界"，模型没有任何渠道拿到可写入的
     * 知识点标识，MASTERY_UPDATE 因此在聊天路径结构性不可达。现在每个返回节点都带本会话代号
     * （新发现节点在此**追加披露**——注册表分配 K(n+1) 起的新码，仓库把追加集写回下一轮输入
     * 的映射表），原始 id 不进结果文本。材料《标题》与正文节选让模型"知道这个知识点讲什么"
     * 而不必再发一轮查询，单条预算内（总结果仍受 2k 轮工具结果预算约束）。
     */
    /**
     * APP_CONTEXT：把本轮**真实**已经装配的应用上下文回给模型（科目、已选题、已知条目/图片、
     * 备份引用、已用轮数）。它不是再查一遍库：所有值都来自本轮输入与工具环已产生的事实，
     * 所以不会把模型编造的 id 洗成真 id。
     */
    /**
     * 工具结果超过 `TutorToolOutcome` 的 6,000 字符预算时，把完整 JSON 留在本地工件，
     * 返回有界预览与 `resultId`；模型用 READ_RESULT 分页回读。工件写失败时退回有效 JSON
     * 预览，绝不返回半截 JSON。
     */
    private suspend fun boundedToolData(
        call: TutorToolCall,
        context: Context,
        fullJson: String,
    ): String {
        if (fullJson.length <= TutorToolOutcome.MAX_TOOL_RESULT_CHARS_EXTENDED) return fullJson
        val store = resultStore
        if (store != null) {
            val scope = context.evidenceIdNamespace ?: context.conversationId
                ?: context.tutorSessionId ?: "local"
            val resultId = try {
                store.write(scope, call.tool.name, fullJson)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (resultId != null) {
                return buildJsonObject {
                    put("resultId", resultId)
                    put("truncated", true)
                    put("totalChars", fullJson.length)
                    put("preview", fullJson.take(3_000))
                    put("nextStep", "用 READ_RESULT 按 offset/limit 回读完整结果")
                }.also { require(it.toString().length <= TutorToolOutcome.MAX_TOOL_RESULT_CHARS_EXTENDED) }
                    .toString()
            }
        }
        return buildJsonObject {
            put("truncated", true)
            put("totalChars", fullJson.length)
            put("preview", fullJson.take(3_000))
            put("resultStore", "UNAVAILABLE")
        }.toString()
    }

    private suspend fun reviewPlanRead(call: TutorToolCall, context: Context): TutorToolExecution {
        val json = context.agentContext?.reviewContextJson
            ?: return TutorToolExecution(
                TutorToolOutcome(call.tool, true, "本轮没有可读的复习上下文；不要反复申请。"),
            )
        return TutorToolExecution(
            TutorToolOutcome(
                call.tool,
                true,
                "已读取今天的复习计划、容量、排程设置和考试日历。",
                dataJson = boundedToolData(call, context, json),
            ),
            resultCount = 1,
        )
    }

    private suspend fun readToolResult(call: TutorToolCall, context: Context): TutorToolExecution {
        val store = resultStore ?: return TutorToolExecution(
            TutorToolOutcome(call.tool, false, "本机没有可回读的工具结果工件存储。", errorKind = "result_store_unavailable"),
        )
        val resultId = call.parameters["resultId"]
            ?: return TutorToolExecution(TutorToolOutcome(call.tool, false, "请提供 resultId。", errorKind = "invalid_parameters"))
        val offset = call.parameters["offset"]?.toIntOrNull() ?: 0
        val limit = (call.parameters["limit"]?.toIntOrNull() ?: 3_000)
            .coerceIn(1, TutorToolCall.MAX_RESULT_CHUNK_CHARS)
        val chunk = try {
            store.read(resultId, offset, limit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return TutorToolExecution(
            TutorToolOutcome(call.tool, false, "这个 resultId 不存在或已经过期；请重新执行产生它的工具。", errorKind = "result_not_found"),
        )
        val json = buildJsonObject {
            put("resultId", chunk.resultId)
            put("offset", chunk.offset)
            put("nextOffset", chunk.nextOffset)
            put("totalChars", chunk.totalChars)
            put("complete", chunk.complete)
            put("text", chunk.text)
        }.toString()
        if (json.length > TutorToolOutcome.MAX_TOOL_RESULT_CHARS_EXTENDED) {
            return TutorToolExecution(TutorToolOutcome(call.tool, false, "回读块超过结果预算，请减小 limit。", errorKind = "result_chunk_too_large"))
        }
        return TutorToolExecution(
            TutorToolOutcome(
                call.tool,
                true,
                "已回读 ${chunk.text.length}/${chunk.totalChars} 字符" +
                    if (chunk.complete) "（已读完）。" else "；继续用 nextOffset=${chunk.nextOffset}。",
                dataJson = json,
            ),
            resultCount = 1,
        )
    }

    private suspend fun appContext(call: TutorToolCall, context: Context): TutorToolExecution {
        val agent = context.agentContext
        val selected = context.selectedQuestion ?: agent?.selectedQuestion
        val requestedSubject = call.parameters["subject"]
        if (requestedSubject != null && requestedSubject.isNotBlank() &&
            requestedSubject !in agent?.subjects.orEmpty() && requestedSubject != context.subject
        ) {
            return TutorToolExecution(
                TutorToolOutcome(
                    tool = call.tool,
                    ok = false,
                    summaryMarkdown = "这个科目不在本轮真实上下文里，未切换。",
                    errorKind = "subject_not_disclosed",
                ),
            )
        }
        val subject = requestedSubject?.takeIf(String::isNotBlank) ?: context.subject
        val fullJson = buildJsonObject {
            put("subject", subject?.let(::JsonPrimitive) ?: JsonNull)
            put("subjects", JsonArray((agent?.subjects.orEmpty() + listOfNotNull(context.subject))
                .distinct().map(::JsonPrimitive)))
            selected?.let { question -> put("selectedQuestion", agentQuestionJson(question)) }
            put("knownEntryIds", JsonArray(agent?.knownEntryIds.orEmpty().map(::JsonPrimitive)))
            put("knownFigureIds", JsonArray(agent?.knownFigureIds.orEmpty().map(::JsonPrimitive)))
            put("backupReferences", JsonArray(agent?.backupReferences.orEmpty().map { backup ->
                buildJsonObject {
                    put("ref", backup.ref)
                    put("displayName", backup.displayName)
                    put("createdAtEpochMillis", backup.createdAtEpochMillis)
                    put("sizeBytes", backup.sizeBytes)
                }
            }))
            put("roundsUsed", agent?.roundsUsed ?: 0)
        }.toString()
        val json = boundedToolData(call, context, fullJson)
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = TutorToolName.APP_CONTEXT,
                ok = true,
                summaryMarkdown = "已读取应用上下文。",
                dataJson = json,
            ),
            resultCount = 1,
            selectedSubject = requestedSubject?.takeIf(String::isNotBlank),
        )
    }

    /**
     * SELECT_QUESTION：从**本轮已披露**的条目里选一道题，回完整题面并把它交给下一轮上下文。
     * 只认本轮 NOTEBOOK_READ/已有上下文真实返回过的 entryId；模型不能凭一个 id 直接读库。
     */
    private suspend fun selectQuestion(call: TutorToolCall, context: Context): TutorToolExecution {
        val entryId = call.parameters["entryId"]
            ?: return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "请提供本轮已检索到的条目 id。", errorKind = "invalid_parameters"))
        val disclosed = context.agentContext?.knownEntryIds.orEmpty() + listOfNotNull(
            context.selectedQuestion?.entryId,
            context.agentContext?.selectedQuestion?.entryId,
        )
        if (entryId !in disclosed) {
            return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "这个条目不在本轮真实检索结果中，未读取。", errorKind = "entry_not_disclosed"))
        }
        val detail = port.readMistakeDetail(entryId)
            ?: return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "这个条目已经不存在，未读取。", errorKind = "entry_not_found"))
        val document = detail.questionDocumentSnapshot?.let { snapshot ->
            runCatching { Json.decodeFromString(QuestionDocument.serializer(), snapshot) }.getOrNull()
        } ?: QuestionDocument(
            id = detail.problemRevisionId,
            title = detail.title,
            blocks = listOf(ContentBlock.Paragraph("stem-$entryId", detail.problemMarkdown)),
        )
        val selected = TutorAgentQuestion(
            entryId = detail.entryId,
            problemId = detail.problemId,
            problemRevisionId = detail.problemRevisionId,
            subject = detail.subject,
            title = detail.title,
            document = document,
            tutorSessionId = detail.tutorSessionId,
            sourceImages = detail.sourceAssets.map { source ->
                val record = source.sourceAsset
                ModelEgressAssetGrant(
                    assetId = record.sourceAssetId,
                    sha256 = record.contentSha256,
                    byteSize = record.byteSize,
                    width = record.width,
                    height = record.height,
                )
            },
        )
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = TutorToolName.SELECT_QUESTION,
                ok = true,
                summaryMarkdown = "已选择题目《${detail.title.take(80)}》。",
                dataJson = agentQuestionJson(selected).toString(),
            ),
            resultCount = 1,
            selectedQuestion = selected,
        )
    }

    /**
     * READ_FIGURE：只读本轮已披露的配图，做字节/尺寸/像素抽检，并把真实图像 grant 交给
     * 下一轮模型调用做视觉自检。语义判断留给模型，本地只保证"给它的确实是这张图"。
     */
    private suspend fun readFigure(call: TutorToolCall, context: Context): TutorToolExecution {
        val assetId = call.parameters["assetId"]
            ?: return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "请提供本轮已披露的配图 id。", errorKind = "invalid_parameters"))
        val disclosed = context.attachedImageAssetIds + context.agentContext?.knownFigureIds.orEmpty() +
            context.agentContext?.feedbackImages.orEmpty().map { it.assetId } +
            listOfNotNull(context.selectedQuestion).flatMap { it.sourceImages.map(ModelEgressAssetGrant::assetId) }
        if (assetId !in disclosed || context.readableFigureIds?.contains(assetId) == false) {
            return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "这张图不在本轮已披露范围内，未读取。", errorKind = "figure_not_disclosed"))
        }
        val inspector = figureInspector ?: return TutorToolExecution(TutorToolOutcome(call.tool, false,
            "本机没有可用的配图读取通道。", errorKind = "figure_unavailable"))
        val feedback = inspector.inspect(assetId)
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = TutorToolName.READ_FIGURE,
                ok = feedback.image != null,
                summaryMarkdown = if (feedback.image != null) "已读取配图，可用下一轮做视觉检查。"
                else "配图不可用或完整性检查未通过。",
                errorKind = if (feedback.image == null) "figure_unavailable" else null,
                dataJson = feedback.dataJson,
            ),
            resultCount = 1,
            feedbackImage = feedback.image,
        )
    }

    /**
     * RUN_JAVASCRIPT：隔离引擎执行通用函数体；`agent.callTool/callAction` 回到真实工具/动作
     * 处理器，副作用只在宿主侧发生一次；成功完成才提交新 state。
     */
    private suspend fun runJavascript(call: TutorToolCall, context: Context): TutorToolExecution {
        val engine = visualEngine ?: return TutorToolExecution(TutorToolOutcome(call.tool, false,
            "本机没有可用的 JavaScript 执行通道。", errorKind = "javascript_unavailable"))
        val script = call.script ?: return TutorToolExecution(TutorToolOutcome(call.tool, false,
            "JavaScript 函数体为空。", errorKind = "javascript_invalid_program"))
        // JS 内连续调用共享同一个**运行中**上下文：SELECT_QUESTION 之后同一脚本里的
        // APP_CONTEXT / KNOWLEDGE_READ 应立即看到新题，而不是等下一轮。
        var running = context
        val durableScope = running.conversationId ?: running.tutorSessionId
        val durableState = durableScope?.let { scope ->
            try {
                javascriptStateStore?.read(scope)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        val initialJavascriptState = call.stateJson
            ?: running.agentContext?.javascriptStateJson
            ?: durableState
        // RUN_JAVASCRIPT 里连续调用是**同一个脚本内的本地事实**：嵌套 NOTEBOOK_READ 的条目、
        // READ_FIGURE 的图片 grant、GENERATE_FIGURE 的图 id、APP_CONTEXT 选的科目都必须
        // 立即进入 running，后面的 callAction 才能对刚检索到的条目执行；结束后还要把同一批事实
        // 带回顶层 TutorToolExecution，否则下一轮模型会“忘了”脚本里刚查到的东西。
        val nestedEntryIds = linkedSetOf<String>()
        val nestedFigureIds = linkedSetOf<String>()
        val nestedFeedback = linkedMapOf<String, com.tingyun.smartmistakebook.core.model.ModelEgressAssetGrant>()
        val nestedSubjects = linkedSetOf<String>()
        var nestedSelectedSubject: String? = null
        fun selectInRunning(question: TutorAgentQuestion) {
            running = running.copy(
                selectedQuestion = question,
                subject = question.subject,
                agentContext = (running.agentContext
                    ?: com.tingyun.smartmistakebook.core.model.TutorAgentContext()).copy(
                    subject = question.subject,
                    selectedQuestion = question,
                    knownEntryIds = (running.agentContext?.knownEntryIds.orEmpty() + question.entryId)
                        .distinct().takeLast(180),
                    knownFigureIds = (running.agentContext?.knownFigureIds.orEmpty() +
                        question.sourceImages.map { it.assetId }).distinct().takeLast(32),
                    subjects = (running.agentContext?.subjects.orEmpty() + question.subject)
                        .distinct().takeLast(32),
                ),
            )
        }
        fun mergeNested(execution: TutorToolExecution) {
            val selected = execution.selectedQuestion
            val feedback = (execution.feedbackImages + listOfNotNull(execution.feedbackImage))
                .distinctBy { it.assetId }
            execution.problemEntryIds.forEach(nestedEntryIds::add)
            selected?.let { nestedEntryIds += it.entryId }
            feedback.forEach { grant ->
                nestedFeedback[grant.assetId] = grant
                nestedFigureIds += grant.assetId
            }
            execution.figure?.figureId?.let { id ->
                nestedFigureIds.add(id)
                if (running.allowGeneratedFigureFeedback) {
                    running = running.copy(readableFigureIds = running.readableFigureIds?.plus(id))
                }
            }
            execution.subjects.forEach(nestedSubjects::add)
            execution.selectedSubject?.let { subject ->
                nestedSelectedSubject = subject
                nestedSubjects += subject
                running = running.copy(
                    subject = subject,
                    agentContext = (running.agentContext
                        ?: com.tingyun.smartmistakebook.core.model.TutorAgentContext()).copy(
                        subject = subject,
                        subjects = (running.agentContext?.subjects.orEmpty() + subject)
                            .distinct().takeLast(32),
                    ),
                )
            }
            selected?.let {
                nestedSubjects += it.subject
                selectInRunning(it)
            }
            val current = running.agentContext
                ?: com.tingyun.smartmistakebook.core.model.TutorAgentContext()
            running = running.copy(
                agentContext = current.copy(
                    knownEntryIds = (current.knownEntryIds + execution.problemEntryIds +
                        listOfNotNull(selected?.entryId)).distinct().takeLast(180),
                    knownFigureIds = (current.knownFigureIds + nestedFigureIds).distinct().takeLast(32),
                    subjects = (current.subjects + execution.subjects +
                        listOfNotNull(execution.selectedSubject, selected?.subject))
                        .distinct().takeLast(32),
                    feedbackImages = (current.feedbackImages + feedback)
                        .distinctBy { it.assetId }.takeLast(4),
                ),
            )
        }
        val result = runTutorJavascript(
            engine = engine,
            allowHostCalls = context.allowJavascriptHostCalls,
            script = script,
            stateJson = initialJavascriptState,
            runTool = { nested ->
                val execution = runTraced(nested, running)
                mergeNested(execution)
                execution.outcome
            },
            runAction = { request ->
                val executor = localActionExecutor
                    ?: return@runTutorJavascript TutorLobbyLocalActionOutcome(
                        request.action.actionId, "UNAVAILABLE", "本机没有可用的应用动作执行器。", ok = false,
                    )
                // 本地动作只能作用于**本轮已知**条目：模型给的 entryId 若在 knownEntryIds 里，
                // 它就是这一动作的目标；否则保留当前题（执行器的目标核对会如实拒绝越界 id）。
                val requestedEntryId = request.parameters["entryId"]
                val knownEntryIds = running.agentContext?.knownEntryIds.orEmpty()
                val actionEntryId = requestedEntryId?.takeIf { it in knownEntryIds }
                    ?: running.selectedQuestion?.entryId
                executor.execute(
                    TutorLocalActionCommand(
                        logicalOperationId = running.evidenceIdNamespace
                            ?: "tutor-js-${running.conversationId ?: running.tutorSessionId ?: "local"}",
                        conversationId = running.conversationId ?: running.tutorSessionId ?: "javascript",
                        request = request,
                        context = TutorLocalActionContext(
                            captureSessionId = running.tutorSessionId,
                            libraryProblemId = actionEntryId,
                            attachedImageAssetIds = running.attachedImageAssetIds,
                        ),
                        exportEntryIds = knownEntryIds,
                        roundOrdinal = 0,
                        allowedBackupRefs = running.agentContext?.backupReferences.orEmpty().map { it.ref },
                    ),
                )
            },
        )
        if (result.outcome.ok && result.stateJson != null && durableScope != null) {
            try {
                javascriptStateStore?.write(durableScope, result.stateJson)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // State persistence is best-effort; the current turn already has the value.
            }
        }
        return TutorToolExecution(
            outcome = result.outcome,
            resultCount = if (result.outcome.ok) 1 else null,
            problemEntryIds = nestedEntryIds.toList(),
            selectedQuestion = running.selectedQuestion?.takeIf { it != context.selectedQuestion },
            feedbackImages = nestedFeedback.values.toList(),
            figureIds = nestedFigureIds.toList(),
            javascriptState = result.stateJson,
            subjects = nestedSubjects.toList(),
            selectedSubject = nestedSelectedSubject,
        )
    }

    /**
     * SELECT_QUESTION / APP_CONTEXT 返回给模型（以及 JS 宿主）的题目对象。
     *
     * `TutorToolOutcome.dataJson` 有 6,000 字符硬上限；完整 QuestionDocument 很容易超过它，
     * 旧实现直接构造就会抛 `IllegalArgumentException`，`runTraced` 再折成一句“查询没有完成”。
     * 完整题面已经在下一轮提示词的 selectedQuestion 里，所以超限时这里只省略 `document`、
     * 保留 id/标题/图 id 并显式标记 `documentOmitted`——可见的降级，不是静默失败。
     */
    private fun agentQuestionJson(question: TutorAgentQuestion): JsonObject {
        val full = buildJsonObject {
            put("entryId", question.entryId)
            put("problemId", question.problemId)
            put("problemRevisionId", question.problemRevisionId)
            put("subject", question.subject)
            put("title", question.title.take(240))
            put("document", Json.parseToJsonElement(
                Json.encodeToString(QuestionDocument.serializer(), question.document),
            ))
            question.tutorSessionId?.let { put("tutorSessionId", it) }
            put("sourceImageAssetIds", JsonArray(question.sourceImages.map { JsonPrimitive(it.assetId) }))
        }
        if (full.toString().length <= MAX_QUESTION_TOOL_DATA_CHARS) return full
        return buildJsonObject {
            put("entryId", question.entryId)
            put("problemId", question.problemId)
            put("problemRevisionId", question.problemRevisionId)
            put("subject", question.subject)
            put("title", question.title.take(240))
            put("documentOmitted", true)
            put("documentChars", full.toString().length)
            question.tutorSessionId?.let { put("tutorSessionId", it) }
            put("sourceImageAssetIds", JsonArray(question.sourceImages.map { JsonPrimitive(it.assetId) }))
        }
    }

    private suspend fun knowledgeRead(
        subject: String,
        terms: List<String>,
        context: Context,
    ): TutorToolExecution {
        // D-Q3：内容还在后台就位（首装中 / 上次失败待重试）时如实说"准备中"。
        // ok=true 是有意的：适配层只渲染 ok=true 的 summary（失败形态只给 `[失败 kind]`），
        // 这里需要模型把"稍后再查"讲给学生，所以不能走失败形态。
        val availability = knowledgeBaseAvailability.value
        if (!availability.isReady) {
            android.util.Log.i(
                "TutorKnowledgeContext",
                "KNOWLEDGE_READ withheld: knowledge base not ready ($availability)",
            )
            return TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = TutorToolName.KNOWLEDGE_READ,
                    ok = true,
                    summaryMarkdown = "知识库还在准备中，本次没有可读的知识点；稍后再查一次即可。",
                ),
                resultCount = 0,
            )
        }
        val questionText = terms.joinToString(" ")
        val features = KnowledgeSearchFeatureExtractor.fromQuestion(questionText)
        // B35：召回口改形（candidates + indexComplete）；工具结果形态与条数不变，标记由
        // 讲题装配层合成披露。
        val nodes = port.readSubjectKnowledgeRecallCandidates(
            subject = subject,
            searchFeatures = features,
            // A2：查询深度 = 金标融合臂的 512（稠密腿的重排域）；queryText 让稠密腿在场。
            limit = MAX_KNOWLEDGE_RECALL_CANDIDATES,
            queryText = questionText,
            // A2：渲染/取材料前显式截到展示条数——工具结果形态与条数不变，512 不进 prompt。
        ).candidates.take(KNOWLEDGE_READ_NODE_LIMIT)
        if (nodes.isEmpty()) {
            return TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = TutorToolName.KNOWLEDGE_READ,
                    ok = true,
                    summaryMarkdown = "知识库里没有匹配的知识点。",
                ),
                resultCount = 0,
            )
        }
        val registry = context.knowledgeCodeRegistry
        val materials = nodeMaterialRecords(subject, nodes)
        val header = if (registry != null) {
            "知识点候选 ${nodes.size} 个（代号 K1..Kn 本会话有效，写掌握度时 terms 填代号）："
        } else {
            "知识点候选 ${nodes.size} 个："
        }
        val body = BudgetedLines(TutorToolOutcome.MAX_TOOL_RESULT_CHARS - TRUNCATION_NOTE_RESERVE_CHARS)
        body.add(header)
        nodes.forEachIndexed { index, node ->
            val code = registry?.assign(
                TutorKnowledgeCode(
                    knowledgeNodeId = node.knowledgeNodeId,
                    displayName = node.displayName,
                    role = TutorKnowledgeCodeRole.TOOL_DISCOVERED,
                ),
            )
            val marker = code ?: "${index + 1}"
            val boundary = node.boundaryMarkdown?.let { safeTruncateMarkdown(flattenLineBreaks(it), 80) }
            val prefix = "$marker. ${node.displayName}${boundary?.let { "：$it" } ?: ""}"
            val material = materials[node.knowledgeNodeId]
            if (material == null) {
                body.add("$prefix｜$KNOWLEDGE_READ_NO_MATERIAL_MARKER")
            } else {
                // 标题原样（不截断、不改写）；只让正文节选参与预算收缩。
                body.addWithTrimmableExcerpt(
                    skeleton = "$prefix｜材料《${material.title}》",
                    excerpt = safeTruncateMarkdown(
                        flattenLineBreaks(material.contentMarkdown),
                        KNOWLEDGE_READ_MATERIAL_EXCERPT_CHARS,
                    ),
                    maxExcerptChars = KNOWLEDGE_READ_MATERIAL_EXCERPT_CHARS,
                )
            }
        }
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = TutorToolName.KNOWLEDGE_READ,
                ok = true,
                summaryMarkdown = body.render(
                    truncationNote = "已截断：${body.droppedCount} 项未显示，" +
                        "${body.trimmedCount} 行节选缩短。",
                ),
            ),
            resultCount = nodes.size,
        )
    }

    /**
     * KNOWLEDGE_CATALOG_READ：已审知识目录检索，返回写侧唯一接受的精确身份
     * `nodeId@taxonomyVersion`。名称/章节路径只用来让模型判断“这是不是同一个知识点”；
     * 写侧（RECLASSIFY_PROBLEM）仍由仓库按目录重新校验，编造的身份到不了数据库。
     *
     * 与 KNOWLEDGE_READ 的分工是刻意的：那一条走会话代号、原始 id 不进结果（D5）；
     * 这一条只服务“改知识点关联”，必须给出真实身份，否则模型无法指定目标。
     */
    private suspend fun knowledgeCatalogRead(
        call: TutorToolCall,
        context: Context,
    ): TutorToolExecution {
        val search = catalogSearch ?: return TutorToolExecution(
            TutorToolOutcome(
                tool = call.tool,
                ok = false,
                summaryMarkdown = "本机知识目录尚未就绪，暂时读不到可写的知识点身份；不要编造。",
                errorKind = "catalog_unavailable",
            ),
        )
        val query = call.terms.joinToString(" ").take(MAX_CATALOG_QUERY_CHARS)
        val hits = try {
            search(query)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return TutorToolExecution(
                TutorToolOutcome(
                    tool = call.tool,
                    ok = false,
                    summaryMarkdown = "知识目录检索没有完成，可以换个说法再试。",
                    errorKind = "catalog_unavailable",
                ),
            )
        }
        val scoped = context.subject?.let { subject -> hits.filter { it.subject == subject } } ?: hits
        val limited = scoped.take(MAX_CATALOG_READ_HITS)
        val data = buildJsonObject {
            put("query", query)
            put("items", JsonArray(limited.map { hit ->
                buildJsonObject {
                    put("nodeId", hit.node.nodeId)
                    put("taxonomyVersion", hit.node.taxonomyVersion)
                    put("name", hit.name.take(120))
                    put("subject", hit.subject)
                    put("chapterPath", JsonArray(hit.chapterPath.take(6).map { JsonPrimitive(it.take(60)) }))
                    put("snippet", safeTruncateMarkdown(flattenLineBreaks(hit.snippet), 120))
                }
            }))
        }.toString()
        val summary = if (limited.isEmpty()) {
            "知识目录里没有匹配「$query」的节点。"
        } else {
            buildString {
                append("知识目录匹配 ").append(limited.size).append(" 个节点：")
                limited.forEachIndexed { index, hit ->
                    append('\n').append(index + 1).append(". ").append(hit.name.take(80))
                    append(" [").append(hit.node.nodeId).append('@')
                        .append(hit.node.taxonomyVersion).append(']')
                    if (hit.chapterPath.isNotEmpty()) {
                        append("（").append(hit.chapterPath.take(3).joinToString("·")).append('）')
                    }
                }
                append("\n改写知识点关联时，方括号里的 nodeId@taxonomyVersion 只能逐字使用，不得改写。")
            }
        }
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = call.tool,
                ok = true,
                summaryMarkdown = summary,
                dataJson = boundedToolData(call, context, data),
            ),
            resultCount = limited.size,
        )
    }

    /**
     * 每个节点取一条**教学优先序**（`role` → `material_type` → `title` → `material_id`）下的
     * 最佳材料；无绑定材料的节点不出现在返回值里，由渲染侧输出显式标记。选择语义零改
     * （仍走 `readBestKnowledgeTeachingMaterialPerNode`），本函数只负责把 record 交给渲染。
     */
    private suspend fun nodeMaterialRecords(
        subject: String,
        nodes: List<KnowledgeNodeSeedRecord>,
    ): Map<String, KnowledgeTeachingMaterialRecord> {
        val nodeIds = nodes.mapTo(linkedSetOf()) { it.knowledgeNodeId }
        return port.readBestKnowledgeTeachingMaterialPerNode(
            subject = subject,
            knowledgeNodeIds = nodeIds,
        )
    }

    private companion object {
        /** `TutorToolOutcome.dataJson` 硬上限 6,000 之前的安全线（题面对象）。 */
        const val MAX_QUESTION_TOOL_DATA_CHARS = 5_000

        /**
         * 渲染/取材料的最终展示条数（工具结果形态的一部分，**不是**查询深度）。
         * A2 起查询深度 = `MAX_KNOWLEDGE_RECALL_CANDIDATES`（512，金标融合臂同构）；
         * 本常量只决定 `readSubjectKnowledgeRecallCandidates(...).take(...)` 的截断点，
         * 512 个候选绝不进结果文本（单工具结果仍受 2k 预算约束）。
         */
        const val KNOWLEDGE_READ_NODE_LIMIT = 5

        /** 正文节选的字符上限；预算不足时只在 [1, 该值] 内继续缩短（标题原样不动）。 */
        const val KNOWLEDGE_READ_MATERIAL_EXCERPT_CHARS = 120

        /** 无绑定材料节点的显式标记：材料段不得静默省略（"无材料"与"未取到"必须可区分）。 */
        const val KNOWLEDGE_READ_NO_MATERIAL_MARKER = "（该节点无材料）"
    }

    /** Structured, paginated catalog summaries shared by every tutor entry point. */
    private suspend fun notebookRead(call: TutorToolCall): TutorToolExecution {
        val parameters = call.parameters
        val offset = parameters["offset"]?.toIntOrNull() ?: if ("offset" in parameters) -1 else 0
        val limit = parameters["limit"]?.toIntOrNull() ?: if ("limit" in parameters) -1 else 10
        val createdFrom = parameters["createdFrom"]?.toLongOrNull()
        val createdTo = parameters["createdTo"]?.toLongOrNull()
        val sort = parameters["sort"] ?: "RECENTLY_CREATED"
        if (offset < 0 || limit !in 1..30 ||
            ("createdFrom" in parameters && (createdFrom == null || createdFrom < 0)) ||
            ("createdTo" in parameters && (createdTo == null || createdTo < 0)) ||
            (createdFrom != null && createdTo != null && createdFrom > createdTo) ||
            sort !in setOf("RECENTLY_CREATED", "RECENTLY_UPDATED")) {
            return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "查询参数无效，请检查分页、时间范围和排序。", errorKind = "invalid_parameters"))
        }
        val searchText = call.terms.joinToString(" ").take(120)
        val subject = parameters["subject"]
        val section = parameters["sectionId"]
        val mastery = parameters["masteryId"]
        val total = port.libraryCatalogCount(searchText, subject, section, mastery, createdFrom, createdTo)
        val rows = port.libraryCatalogPage(searchText, subject, section, mastery, createdFrom, createdTo,
            sort, offset, limit)
        val items = rows.map { row -> buildJsonObject {
            put("entryId", row.entryId)
            put("problemId", row.problemId)
            put("revision", row.problemRevisionId)
            put("title", row.title.take(160))
            put("subject", row.subject.take(80))
            put("summary", safeTruncateMarkdown(flattenLineBreaks(row.problemMarkdown), 300))
        } }.toMutableList()
        fun pageJson() = buildJsonObject {
            put("items", JsonArray(items))
            put("totalCount", total)
            put("offset", offset)
            put("limit", limit)
            put("nextOffset", offset.toLong() + items.size)
            put("hasMore", offset.toLong() + items.size < total)
        }.toString()
        // 整页 JSON 完整交给模型：只受单结果 1,000,000 字符的 OOM 安全上限约束，
        // 不再按旧 4k 轮预算把同一页的条目从尾部删掉。
        val jsonBudget = TutorToolOutcome.MAX_TOOL_RESULT_CHARS_EXTENDED
        while (items.isNotEmpty() && pageJson().length > jsonBudget) items.removeAt(items.lastIndex)
        if (rows.isNotEmpty() && items.isEmpty()) {
            return TutorToolExecution(TutorToolOutcome(call.tool, false,
                "这条题目记录的身份字段超出读取预算，请缩小查询范围。", errorKind = "result_too_large"))
        }
        val shown = rows.take(items.size)
        val summary = if (total == 0) "错题本里没有匹配的条目。" else buildString {
            append("错题本匹配 ").append(total).append(" 条，本次显示 ").append(shown.size).append(" 条。")
            shown.forEach { append("\n").append(it.title.take(60)).append("（").append(it.subject.take(40)).append("）") }
        }.take(600)
        return TutorToolExecution(
            outcome = TutorToolOutcome(call.tool, true, summary, dataJson = pageJson()),
            resultCount = shown.size,
            problemEntryIds = shown.map(LibraryCatalogRow::entryId).distinct(),
            subjects = shown.map(LibraryCatalogRow::subject).distinct(),
        )
    }

    /**
     * 写错题本（T4）：把当前会话已识别、校验通过的真实题存入错题本。
     * 学生确认门已在授权层（explicitActionRequest）把关；此处只做"当前会话确有已识别题面
     * → 校验 → commit"。题面来源强锚定到 draft（学生手机上识别过的真实题），不是模型凭空
     * 生成——防臆造。commitTutorSession 内部幂等（已保存则只返回，不重复落库）。
     *
     * 无会话（无题轮/大厅）时走 [emptyScopeWrite]（K2a）：**没有可写目标**是正常形态，不是错误。
     * 会话在、但题面还没识别出来（reference_not_found）或还没就绪（not_ready）仍是真错误——
     * 那两种情况"有目标但目标不成立"，与"根本没有目标"不是一回事。
     */
    private suspend fun notebookWrite(context: Context): TutorToolExecution {
        val sessionId = context.tutorSessionId
        if (sessionId.isNullOrBlank()) {
            return emptyScopeWrite(
                tool = TutorToolName.NOTEBOOK_WRITE,
                reason = "这次对话没有正在处理的题目",
            )
        }
        // 解析真实 draftId：tutor session 的 sessionId ≠ draftId，需先经
        // readTutorSession(sessionId) 拿记录里的 draftId，再用它读题面 draft。
        val tutorSession = port.readTutorSession(sessionId)
            ?: return TutorToolExecution(
                TutorToolOutcome(
                    tool = TutorToolName.NOTEBOOK_WRITE,
                    ok = false,
                    summaryMarkdown = "当前会话未建立完整讲题上下文，无法保存。",
                    errorKind = "no_tutor_session",
                ),
            )
        val draftId = tutorSession.draftId
        val draft = port.readProblemDraft(draftId)
            ?: return TutorToolExecution(
                TutorToolOutcome(
                    tool = TutorToolName.NOTEBOOK_WRITE,
                    ok = false,
                    summaryMarkdown = "当前会话还没有识别出题目，无法保存。",
                    errorKind = "reference_not_found",
                ),
            )
        val revision = draft.currentRevision
        val issues = CapturedQuestionDocumentValidator.validateForCommit(revision.questionDocument)
        if (issues.isNotEmpty()) {
            return TutorToolExecution(
                TutorToolOutcome(
                    tool = TutorToolName.NOTEBOOK_WRITE,
                    ok = false,
                    summaryMarkdown = "题目尚未准备就绪，无法保存。",
                    errorKind = "not_ready",
                ),
            )
        }
        val now = System.currentTimeMillis()
        val problemId = revision.draftId
        val result = port.commitTutorSession(
            CommitTutorSessionCommand(
                sessionId = sessionId,
                commit = CommitProblemDraftCommand(
                    commandId = "commit-$draftId-$now",
                    draftId = draftId,
                    expectedRevisionNumber = revision.revisionNumber,
                    problemId = problemId,
                    problemRevisionId = "$draftId-rev-${revision.revisionNumber}",
                    practiceUnitId = draftId,
                    errorBookEntryId = "entry-$draftId-$now",
                    estimatedSeconds = 60,
                    committedAtEpochMillis = now,
                ),
            ),
        )
        return TutorToolExecution(
            // B5：这里说的是"这一笔是不是刚写进去的"（false = 这一笔本来就已经存过），
            // 与"有没有复用既有题行"（result.reusedExistingProblem）是两回事。
            outcome = if (result.commit.created) {
                TutorToolOutcome(
                    tool = TutorToolName.NOTEBOOK_WRITE,
                    ok = true,
                    summaryMarkdown = "已保存到错题本。",
                )
            } else {
                TutorToolOutcome(
                    tool = TutorToolName.NOTEBOOK_WRITE,
                    ok = true,
                    summaryMarkdown = "这道题已在错题本里。",
                )
            },
        )
    }

    /**
     * Reads the learner's mastery of the current subject, knowledge-node grained.
     *
     * Two modes, chosen by whether the model named anything:
     * - **list** (`terms` empty): the whole subject's nodes that have evidence,
     *   weakest first — this is what closes the old `take(24)` blind slice,
     *   which was ordered by practice-unit id and therefore showed an arbitrary
     *   24 bindings regardless of how weak or relevant they were.
     * - **focus** (`terms` given): the nodes those words resolve to, each with
     *   its structured history aggregates.
     *
     * The subject is a **disclosure boundary**, not a filter of convenience:
     * the tool may only ever return the subject this session is already working
     * in, which is why the query is scoped by it rather than filtered after the
     * fact. That is also what keeps the result inside the already-disclosed
     * "bounded learning evidence" class (see the tool-loop wiring design §3.6).
     *
     * There is no row cap — the character budget is the real bound — so an
     * oversized result is truncated with a visible note telling the model how to
     * narrow (more specific terms) or to ask for the larger budget.
     */
    private suspend fun masteryRead(
        call: TutorToolCall,
        context: Context,
        allowsExtendedResult: Boolean,
    ): TutorToolExecution {
        val subject = context.subject?.takeIf(String::isNotBlank)
        if (subject == null) {
            // K2a：无题轮/大厅没有科目上下文 = 无范围，不是失败（成功形态走 emptyScopeRead）。
            return emptyScopeRead(
                tool = TutorToolName.MASTERY_READ,
                what = "这个学生的掌握情况",
            )
        }
        val rows = port.readSubjectMastery(context.learnerId, subject)
        if (rows.isEmpty()) {
            return TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = TutorToolName.MASTERY_READ,
                    ok = true,
                    summaryMarkdown = "还没有足够的学习记录来评估掌握情况。",
                ),
                resultCount = 0,
            )
        }
        val budget = if (call.extendedResult && allowsExtendedResult) {
            TutorToolOutcome.MAX_TOOL_RESULT_CHARS_EXTENDED
        } else {
            TutorToolOutcome.MAX_TOOL_RESULT_CHARS
        }
        val now = System.currentTimeMillis()
        val focusNodes = if (call.terms.isEmpty()) {
            null
        } else {
            resolveFocusNodes(subject, call.terms)
        }
        if (focusNodes != null && focusNodes.isEmpty()) {
            return TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = TutorToolName.MASTERY_READ,
                    ok = true,
                    summaryMarkdown = "没有找到与${call.terms.joinToString("、")}匹配的知识点，" +
                        "可以换用材料或题面里的原词再试。",
                ),
                resultCount = 0,
            )
        }
        val selected = (if (focusNodes == null) rows else rows.filter { it.knowledgeNodeId in focusNodes })
            // Sorted here rather than relying on the query's ORDER BY: the query
            // has no LIMIT, so what matters is the order in force when the result
            // budget truncates — the rows dropped have to be the *least* urgent
            // ones, and a weaker node is always more urgent than a stronger one.
            .sortedWith(
                compareBy(
                    SubjectMasteryRecord::lowerBoundIndependentCorrect,
                    SubjectMasteryRecord::displayName,
                    SubjectMasteryRecord::knowledgeNodeId,
                ),
            )
        val aggregates = if (focusNodes == null || selected.isEmpty()) {
            emptyMap()
        } else {
            port.readMasteryAggregates(context.learnerId, selected.mapTo(linkedSetOf()) { it.knowledgeNodeId })
                .associateBy(MasteryAggregateRecord::knowledgeNodeId)
        }
        val unmeasured = focusNodes.orEmpty()
            .filterKeys { nodeId -> selected.none { it.knowledgeNodeId == nodeId } }
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = TutorToolName.MASTERY_READ,
                ok = true,
                summaryMarkdown = renderMasteryRead(
                    subject = subject,
                    rows = selected,
                    aggregates = aggregates,
                    unmeasuredNodes = unmeasured,
                    subjectNodeCount = port.countReviewableKnowledgeNodes(subject),
                    focused = focusNodes != null,
                    atEpochMillis = now,
                    budgetChars = budget,
                ),
            ),
            resultCount = selected.size,
        )
    }

    /**
     * Resolves the model's words to knowledge nodes of the current subject via
     * the reviewed search index, keeping the display names so a node that has no
     * evidence yet can still be reported by name rather than as an opaque id.
     *
     * 路由 = **v1 生产形状：裸 B 路 limit=[MASTERY_FOCUS_RESOLUTION_LIMIT]**（聚焦的
     * 输出形态与条数上限不变，D7）。2026-09-22 曾统一成 B512→A 精排，金标实测净伤害
     * 后当日回滚（docs/kb-vector-topic-decision.md §3.2、KD-24）。
     */
    private suspend fun resolveFocusNodes(subject: String, terms: List<String>): Map<String, String> {
        val features = KnowledgeSearchFeatureExtractor.fromQuestion(terms.joinToString(" "))
        if (features.isEmpty()) return emptyMap()
        return port.readSubjectKnowledgeRecallCandidates(
            subject = subject,
            searchFeatures = features,
            limit = MASTERY_FOCUS_RESOLUTION_LIMIT,
        ).candidates.associate { node -> node.knowledgeNodeId to node.displayName }
    }

    private fun renderMasteryRead(
        subject: String,
        rows: List<SubjectMasteryRecord>,
        aggregates: Map<String, MasteryAggregateRecord>,
        unmeasuredNodes: Map<String, String>,
        subjectNodeCount: Int,
        focused: Boolean,
        atEpochMillis: Long,
        budgetChars: Int,
    ): String {
        val body = BudgetedLines(budgetChars - TRUNCATION_NOTE_RESERVE_CHARS)
        val header = buildString {
            append("掌握情况（科目 $subject")
            if (focused) append("，聚焦查询") else append("，按最弱优先")
            append("）：")
            if (focused) {
                append("命中 ${rows.size} 个已有证据的知识点")
                if (unmeasuredNodes.isNotEmpty()) append("，另有 ${unmeasuredNodes.size} 个尚无学习证据")
            } else {
                append("${rows.size} 个知识点已有学习证据")
                val remaining = subjectNodeCount - rows.size
                if (remaining > 0) append("，该科另有 $remaining 个尚无学习证据")
            }
            append('。')
        }
        body.add(header)
        body.add("列：序号. 名称|粒度|保守掌握度|区间|证据量|状态|最近证据|最近独立错误|绑定错题数")
        rows.forEachIndexed { index, row ->
            body.add(
                "${index + 1}. ${row.displayName}|${row.granularity}|" +
                    "${"%.2f".format(row.lowerBoundIndependentCorrect)}|" +
                    "${masteryIntervalText(row)}|" +
                    "${"%.2f".format(row.evidenceMass)}|${row.status}|" +
                    "${TutorEvidenceRecency.of(row.lastEvidenceAtEpochMillis, atEpochMillis)}|" +
                    "${TutorEvidenceRecency.of(row.lastIndependentErrorAtEpochMillis, atEpochMillis)}|" +
                    "${row.boundQuestionCount}",
            )
            aggregates[row.knowledgeNodeId]?.let { detail ->
                appendAggregateDetail(body, detail, row, atEpochMillis)
            }
        }
        unmeasuredNodes.entries.sortedBy { it.value }.forEach { (_, name) ->
            body.add("$name|尚无学习证据")
        }
        return body.render(
            truncationNote = "已截断：还有 ${body.droppedCount} 项未显示。" +
                "可用更具体的 terms 收窄查询，或对单次查询申请扩展预算（extendedResult=true）。",
        )
    }

    /**
     * KF-20（批次 2 §2.2）：区间列由 s/f **现算**（`MasteryEstimateMath.interval`，两位小数）。
     * 无证据（s + f <= 0）退化为 `—`——"没有证据"不是"区间很宽"。
     */
    private fun masteryIntervalText(row: SubjectMasteryRecord): String {
        if (row.successWeight + row.failureWeight <= 0.0) return "—"
        val interval = MasteryEstimateMath.interval(row.successWeight, row.failureWeight)
        return "${"%.2f".format(interval.lower)}~${"%.2f".format(interval.upper)}"
    }

    private fun appendAggregateDetail(
        body: BudgetedLines,
        detail: MasteryAggregateRecord,
        row: SubjectMasteryRecord,
        atEpochMillis: Long,
    ) {
        body.add(
            "   独立答对 ${detail.independentCorrectCount} 次（跨 " +
                "${detail.independentCorrectItemFamilyCount} 个题目族、" +
                "${detail.independentCorrectStudyDayCount} 个学习日），最近 " +
                "${TutorEvidenceRecency.of(detail.lastIndependentCorrectAtEpochMillis, atEpochMillis)}",
        )
        body.add(
            "   独立错误 ${detail.independentErrorCount} 次，最近 " +
                "${TutorEvidenceRecency.of(detail.lastIndependentErrorAtEpochMillis, atEpochMillis)}",
        )
        body.add(
            "   讲题/测验证据 接受 ${detail.acceptedModelEvidenceCount} 条、" +
                "被拒 ${detail.rejectedModelEvidenceCount} 条，最近接受 " +
                "${TutorEvidenceRecency.of(detail.lastAcceptedModelEvidenceAtEpochMillis, atEpochMillis)}",
        )
        // KF-20（批次 2 §2.2）：记忆行（E 判据的展示依据）——无记忆卡时不输出该行。
        val stability = row.memoryStabilityDays
        val lastAttempt = row.lastAttemptAtEpochMillis
        if (stability != null && lastAttempt != null) {
            body.add(
                "   记忆：稳定度 ${"%.1f".format(stability)} 天，上次作答 " +
                    TutorEvidenceRecency.of(lastAttempt, atEpochMillis),
            )
        }
    }

    /**
     * Collects lines up to a character budget and counts what did not fit.
     *
     * The count is the point: a silently shortened list would read as the whole
     * subject, and the model would conclude there is nothing more to look at.
     */
    private class BudgetedLines(private val budgetChars: Int) {
        private val lines = mutableListOf<String>()
        private var usedChars = 0
        var droppedCount = 0
            private set
        var trimmedCount = 0
            private set

        fun add(line: String) {
            val cost = line.length + 1
            if (usedChars + cost > budgetChars) {
                droppedCount += 1
                return
            }
            lines += line
            usedChars += cost
        }

        /**
         * 预算不足时先缩短 [excerpt]（仍走 [safeTruncateMarkdown]，不切坏公式/半句），
         * 缩不下才整行丢弃；两种裁剪都计数。
         *
         * 消灭的失败：整行丢弃会让模型把被丢的节点当成"不存在"（静默缺失）。所以优先保住
         * `skeleton`（节点存在、绑的是哪份材料），只让正文节选让步。
         */
        fun addWithTrimmableExcerpt(skeleton: String, excerpt: String, maxExcerptChars: Int) {
            val full = skeleton + excerpt
            if (usedChars + full.length + 1 <= budgetChars) {
                lines += full
                usedChars += full.length + 1
                return
            }
            val available = budgetChars - usedChars - skeleton.length - 1
            if (available >= 1) {
                val shortened = safeTruncateMarkdown(excerpt, minOf(maxExcerptChars, available))
                lines += skeleton + shortened
                usedChars += skeleton.length + shortened.length + 1
                trimmedCount += 1
            } else {
                droppedCount += 1
            }
        }

        fun render(truncationNote: String): String = buildString {
            append(lines.joinToString("\n"))
            if (droppedCount + trimmedCount > 0) {
                append('\n')
                append(truncationNote)
            }
        }
    }


    private suspend fun masteryUpdate(call: TutorToolCall, context: Context): TutorToolExecution {
        // 模型只给语义元素（direction/understanding/代号锚），weight 与
        // 一切门控由本地 MasteryWriteGate 决定——模型无数值权，无关键词猜测。
        // TutorToolCall.init 已强制 MASTERY_UPDATE 必须带 direction/understanding；
        // 此处仍按"宁漏记"防御：缺字段时拒写而非默认负向。
        val direction = call.direction
        val understanding = call.understanding
        // 单一代号通道（D5）：terms[0] 是**本会话代号**（K1..Kn），不是原始 id。
        // 白名单前哨在仓库的轮次判定（Route B 背底）与 native schema enum（Route A 约束
        // 解码）；这里是解析落点——代号 → 原始 id + 角色（anchor_class 由角色机械确立）。
        val codeTerm = call.terms.firstOrNull().orEmpty()
        val registry = context.knowledgeCodeRegistry
        if (registry == null) {
            // K2a：这次对话根本没有代号通道（大厅 / 无会话）＝**没有已披露的知识点**，
            // 也就没有可写目标。这是正常形态，不是"调用失败"；写口一如既往什么都没有发生。
            return emptyScopeWrite(
                tool = TutorToolName.MASTERY_UPDATE,
                reason = "这次对话还没有已披露的知识点",
            )
        }
        val resolved = registry.resolve(codeTerm)
        if (resolved == null) {
            // 结构性拒（协议错误路径）：编造/未披露代号没有可解析的目标，不进 gate、
            // 不落任何观察行（没有知识节点可以挂靠审计）。有代号通道而代号对不上，
            // 与"没有通道"是两回事——前者是协议错误，后者是空范围（上面那支）。
            return TutorToolExecution(
                TutorToolOutcome(
                    tool = TutorToolName.MASTERY_UPDATE,
                    ok = false,
                    summaryMarkdown = "该代号不在本会话已披露的知识点中，未执行。",
                    errorKind = "invalid_knowledge_code",
                ),
            )
        }
        val knowledgeNodeId = resolved.knowledgeNodeId
        // 结果回显（批次 0 条目 5a）：这次写入落到哪个知识点——**会话代号 + 节点名**。
        // 原始 id 永不进结果文本（D5 契约：原始 id 不进 prompt/工具参数）；名称本就随
        // 代号表与教学参考对模型披露过，回显不越界。消灭的失败：代号解析错/写进无关节点时，
        // 接受与被拒两种结果此前都读不出目标，模型与学生都没法当场发现写错了知识点。
        // 解析出的条目必带本会话代号（注册表只对已赋码条目建索引），null 说明注册表坏掉——
        // 宁可失败关闭，也不要印出「null」或静默退回无目标的旧形态。
        val targetCode = requireNotNull(resolved.code) {
            "A resolved knowledge code must carry its session code"
        }
        val targetLabel = "$targetCode「${resolved.displayName}」"
        val anchorClass = KnowledgeAnchorClass.of(resolved.role).name
        val now = System.currentTimeMillis()
        if (direction == null || understanding == null) {
            return TutorToolExecution(
                TutorToolOutcome(
                    tool = TutorToolName.MASTERY_UPDATE,
                    ok = false,
                    summaryMarkdown = "这条学习证据缺少模型的方向/理解判断，未计入掌握度。",
                    errorKind = "rejected:missing_semantics",
                ),
            )
        }

        // 写入口（D-M M4）：锚定、三路配额、门评估、D9 降权、幂等 id、被拒观察行
        // 全部在 KnowledgeEvidenceWriter 一处发生——本执行器只提供讲题通道的语义输入
        //（方向/理解档/理由/置信 + 两处本地可核查性核对）。
        val writeOutcome = evidenceWriter.write(
            KnowledgeEvidenceWriteRequest(
                learnerId = context.learnerId,
                channel = KnowledgeEvidenceChannel.MODEL_CHAT,
                namespace = context.evidenceIdNamespace,
                discriminator = call.tool.name,
                conversationId = context.conversationId,
                knowledgeNodeId = knowledgeNodeId,
                direction = direction,
                understanding = understanding,
                evidenceConfidence = call.confidence,
                reasonMarkdown = call.rationale,
                anchorClass = anchorClass,
                requiredSubject = context.subject,
                // 讲题通道本地拿不到"学生懂了"的客观佐证（研究 §1：本地无可靠语义
                // 信号），故 MASTERED 的可核查性改为数模型 rationale 里逐字引用的
                // 证据锚条数（档2，spec 2026-09-06 §1；档1 prompt 规范同源）。
                hasObjectiveSupport = false,
                // 只数**引文真出现在本会话文本里**的锚：档1 规范要求"逐字引用学生
                // 原话"，仅数引号会让 `"因为""所以"` 这类编造凑够门槛。
                // **正向各档都消费这个值**（MASTERED ≥2，其余正向 ≥1，2026-09-13 的正向底线），
                // 因此不能只在 MASTERED 时核对——否则 CONFIDENT 会拿"引号数"冒充"已核实锚"，
                // 编造的引文照样本进库。负向不消费，省掉这次回读。
                evidenceAnchorCount = if (direction == TutorEvidenceDirection.POSITIVE) {
                    MasteryWriteGate.verifiedEvidenceAnchorCount(
                        rationale = call.rationale,
                        verifiableText = verifiableSessionText(context),
                    )
                } else {
                    0
                },
                // 反向的客观核对（研究 tutor-evidence-gate §3.2）：学生在本轮答错过
                // 模型自己出的检查题时，模型再判 POSITIVE 就是口头声明压过行为证据。
                // 这与"有没有佐证"是两个方向——此处查的是"有没有反驳"。门只对
                // POSITIVE 消费它，故只在正向判断时才付这次回读的成本。
                objectiveAnswersContradictPositive =
                    direction == TutorEvidenceDirection.POSITIVE &&
                        objectiveAnswersContradictPositive(context),
                attentionFactor = context.attentionFactor,
                occurredAtEpochMillis = now,
            ),
        )
        return when (writeOutcome) {
            is KnowledgeEvidenceWriteOutcome.Accepted -> TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = TutorToolName.MASTERY_UPDATE,
                    ok = true,
                    summaryMarkdown = "学习证据已记录：$targetLabel ${direction.name} " +
                        "weight=${writeOutcome.weight}",
                ),
            )
            is KnowledgeEvidenceWriteOutcome.Rejected -> TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = TutorToolName.MASTERY_UPDATE,
                    ok = false,
                    summaryMarkdown = "这条学习证据未通过校验，未计入掌握度" +
                        "（${writeOutcome.reason.name}）——目标知识点 $targetLabel。",
                    errorKind = "rejected:${writeOutcome.reason.name}",
                ),
            )
        }
    }

    /**
     * 生图工具执行分支。模型给出用途、说明以及所选方法的程序或图像提示词。
     *
     * **源图只可能来自本地**：REDRAW_PROBLEM 经 会话 → 草稿 → 规范资产记录 解析，由生成器
     * 在读取时再逐位核对（`vault.resolve` 是唯一实现）；模型的任何字段都进不了源图
     * （[TutorFigureRequest] 里根本没有模型可填的图片字段）。
     *
     * 结果只回 id + 状态（不回字节）；**没有当前题时两种 kind 都不生成**（F2：无锚点的
     * GENERATE_PROCESS 也是一次付费出网），按 K2a 空范围处理（ok=true、不报错，免得模型
     * 下一轮换着法再试），通道缺失或生成失败才回错误结果。
     */
    private suspend fun generateFigure(call: TutorToolCall, context: Context): TutorToolExecution {
        // 直接调用 runTraced 也必须校验生成器的真实 JS 能力。
        // 不支持 JS 的生成器不得将这次请求当成图像模型派发。
        if (call.figureMethod == FigureGenerationMethod.JS && figureGenerator?.supports(FigureGenerationMethod.JS) != true) {
            return TutorToolExecution(
                TutorToolOutcome(
                    tool = call.tool,
                    ok = false,
                    summaryMarkdown = JS_FIGURE_UNAVAILABLE_SUMMARY,
                    errorKind = FIGURE_METHOD_UNAVAILABLE,
                ),
            )
        }
        // TutorToolCall.init 已强制 GENERATE_FIGURE 必带 kind + description；此处按
        // "宁拒不猜"防御：缺字段时不生成而不是默认一种图。
        val kind = requireNotNull(call.figureKind) {
            "GENERATE_FIGURE kind is contract-enforced"
        }
        val description = requireNotNull(call.figureDescription) {
            "GENERATE_FIGURE description is contract-enforced"
        }
        // 4E WG-04b：模型显式选择的图像操作；旧调用按 kind 取旧默认（REDRAW→EDIT、
        // PROCESS→GENERATE）。kind 只映射 purpose；JS 分支使用独立 program。
        val operation = call.figureImageOperation ?: kind.defaultImageOperation()
        val purpose = kind.figureGenerationPurpose()
        val generator = figureGenerator
            ?: return TutorToolExecution(
                TutorToolOutcome(
                    tool = call.tool,
                    ok = false,
                    summaryMarkdown = "本机没有可用的生图通道，未生成配图；不要反复申请。",
                    errorKind = FIGURE_UNAVAILABLE,
                ),
                figure = TutorToolFigureTrace(
                    kind = kind,
                    method = FigureGenerationMethod.IMAGE_MODEL,
                    purpose = purpose,
                    status = FigureGenerationStatus.UNAVAILABLE,
                ),
            )
        val draft = currentDraft(context)
        val selected = context.selectedQuestion
        val sourceFreeLocalIllustration = context.allowsLocalExplanationWithoutSavedQuestion &&
            kind == TutorFigureKind.GENERATE_PROCESS && call.figureMethod == FigureGenerationMethod.JS &&
            operation == FigureImageOperation.GENERATE
        if (draft == null && selected == null && context.currentQuestionDocument == null && !sourceFreeLocalIllustration) {
            return emptyScopeFigure(
                call = call,
                kind = kind,
                purpose = purpose,
                summaryMarkdown = "本轮没有可画的题：这次对话没有正在处理的题目。" +
                    "不必重复申请，直接回答学生的问题。",
            )
        }
        val source = if (selected != null) {
            val grant = selected.sourceImages.firstOrNull()
            grant?.let {
                port.readCanonicalSourceAsset(it.assetId)?.takeIf { record ->
                    record.contentSha256 == it.sha256 && record.byteSize == it.byteSize &&
                        record.width == it.width && record.height == it.height && record.mimeType.startsWith("image/")
                }
            }
        } else draft?.sourceAsset
        val sourceSheet = when {
            operation == FigureImageOperation.GENERATE -> null
            call.figureMethod == FigureGenerationMethod.JS -> source
            source != null -> source
            else -> return emptyScopeFigure(call, kind, purpose,
                "本轮没有可验证的已授权源图，未执行图片编辑；可选择 GENERATE 生成新图。")
        }
        val problemContext = selected?.document?.let {
            kotlinx.serialization.json.Json.encodeToString(com.tingyun.smartmistakebook.core.model.QuestionDocument.serializer(), it)
        } ?: draft?.currentRevision?.let { revision ->
            revision.title + "\n" + kotlinx.serialization.json.Json.encodeToString(
                com.tingyun.smartmistakebook.core.model.QuestionDocument.serializer(), revision.questionDocument.document)
        } ?: context.currentQuestionDocument?.let { document ->
            (document.title ?: "当前题") + "\n" + kotlinx.serialization.json.Json.encodeToString(
                com.tingyun.smartmistakebook.core.model.QuestionDocument.serializer(), document)
        }
        val result = try {
            generator.generate(
                TutorFigureRequest(
                    kind = kind,
                    description = description,
                    method = call.figureMethod ?: FigureGenerationMethod.IMAGE_MODEL,
                    program = call.figureProgram,
                    stateJson = call.stateJson,
                    imageOperation = operation,
                    // 模型给的具体提示词原样交给图像 API；null = 旧调用沿用历史指令。
                    imagePrompt = call.figureImagePrompt,
                    sourceSheet = sourceSheet,
                    // GENERATE_PROCESS 的当前题上下文（标题；本地取，模型不可填）。
                    problemContext = problemContext,
                    // 4E.1：持久派发预留的父操作 = 本轮模型任务 requestId（工具环的命名空间）。
                    parentOperationId = context.evidenceIdNamespace,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            TutorFigureResult(
                figureId = null,
                status = TutorFigureStatus.FAILED,
                diagnostics = "FIGURE_GENERATOR_EXCEPTION: ${failure.javaClass.simpleName}"
                    .take(TutorFigureResult.MAX_DIAGNOSTICS_CHARS),
            )
        }
        // A2：REDRAW 的图若落在一道**已保存**的题上（会话有 commit receipt），补一条
        // 视觉引用（角色由 kind 单源派生 = CLEAN_IMAGE）——这是"题重绘 →
        // problem_revision_source_asset"那条去向，导出取图（B6）按它就能看见这张重绘；
        // 未保存的会话没有 revision，跳过（消息引用仍然成立）。
        if (
            result.status == TutorFigureStatus.GENERATED &&
            kind == TutorFigureKind.REDRAW_PROBLEM &&
            result.figureId != null
        ) {
            attachGeneratedRedrawToRevision(context, result.figureId, kind)
        }
        // 4E WG-04b：痕迹记录**实际执行**的方法/用途/逻辑操作与终态；旧行（null）由
        // TutorToolFigureTrace 的默认值保持逐字不变。
        val figureTrace = TutorToolFigureTrace(
            kind = kind,
            figureId = result.figureId,
            model = result.model,
            generatedNow = result.generatedNow,
            method = call.figureMethod ?: FigureGenerationMethod.IMAGE_MODEL,
            purpose = purpose,
            operationId = result.operationId,
            status = result.traceStatus(),
            caption = description.takeIf { result.figureId != null },
            programId = result.programId,
            snapshotId = result.snapshotId,
        )
        val diagnostic = result.diagnostics.orEmpty()
            .filter { char -> !char.isISOControl() || char == '\n' }
            .take(TutorFigureResult.MAX_DIAGNOSTICS_CHARS)
        return when (result.status) {
            TutorFigureStatus.GENERATED -> TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = call.tool,
                    ok = true,
                    // 宿主返回的是可内嵌的资产引用，既不回传图片字节，也不开放其他资产。
                    summaryMarkdown = "配图已生成（id：${result.figureId}，状态：已生成）。" +
                        "不要再申请同一张图。" +
                        result.figureId?.takeIf { it.length in 1..128 && it.matches(Regex("[A-Za-z0-9_.:-]+")) }
                            ?.let { " 在相关讲解段落后单独放置 [[figure:$it]]，只可原样使用这个本地标记。" }.orEmpty(),
                ),
                figure = figureTrace,
            )

            TutorFigureStatus.FAILED -> TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = call.tool,
                    ok = false,
                    summaryMarkdown = if (call.figureMethod == FigureGenerationMethod.JS) {
                        "JS 绘图执行失败。" + diagnostic.takeIf(String::isNotBlank)
                            ?.let { "执行诊断：$it\n" }.orEmpty() +
                            "根据诊断修改 program，在剩余预算允许时再次调用 GENERATE_FIGURE，" +
                            "也可选择其他可用方法；保留同一绘图目标的 description。"
                    } else {
                        "配图没有生成成功，可以稍后再试一次。"
                    },
                    errorKind = FIGURE_FAILED,
                ),
                figure = figureTrace,
            )

            TutorFigureStatus.UNAVAILABLE -> {
                // 不可归属的引擎故障使用独立错误码，避免把设施失败当作程序错误。
                val engineUnattributed =
                    result.diagnostics?.contains(UNATTRIBUTED_DIAGNOSTIC_PREFIX) == true
                TutorToolExecution(
                    outcome = TutorToolOutcome(
                        tool = call.tool,
                        ok = false,
                        summaryMarkdown = if (engineUnattributed) {
                            FIGURE_ENGINE_UNATTRIBUTED_SUMMARY + diagnostic.takeIf(String::isNotBlank)
                                ?.let { " 执行诊断：$it" }.orEmpty()
                        } else if (call.figureMethod == FigureGenerationMethod.JS) {
                            "本机 JS 绘图执行环境当前不可用。" + diagnostic.takeIf(String::isNotBlank)
                                ?.let { "执行诊断：$it\n" }.orEmpty() +
                                "可选择其他可用方法完成配图。"
                        } else {
                            "本机没有可用的生图通道（未配置可用的图像模型），" +
                                "未生成配图；不要反复申请。"
                        },
                        errorKind = if (engineUnattributed) {
                            FIGURE_ENGINE_UNATTRIBUTED
                        } else {
                            FIGURE_UNAVAILABLE
                        },
                    ),
                    figure = figureTrace,
                )
            }

            // 生成器判定源图不足（例如缝核对失败后的 NEED_SOURCE）：没有出网、没有产物，
            // 结果按 K2a 的"本轮不生成"形态回给模型，但痕迹如实记录终态。
            TutorFigureStatus.NEED_SOURCE -> TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = call.tool,
                    ok = true,
                    summaryMarkdown = "这次没有可用的源图，未生成配图；不必重复申请，" +
                        "直接回答学生的问题。",
                ),
                figure = figureTrace,
            )
        }
    }

    /** 生图空范围（无题/无源图）：ok=true、不调用生成器，痕迹如实记录终态与用途。 */
    private fun emptyScopeFigure(
        call: TutorToolCall,
        kind: TutorFigureKind,
        purpose: FigureGenerationPurpose,
        summaryMarkdown: String,
    ): TutorToolExecution = TutorToolExecution(
        outcome = TutorToolOutcome(
            tool = call.tool,
            ok = true,
            summaryMarkdown = summaryMarkdown,
        ),
        figure = TutorToolFigureTrace(
            kind = kind,
            method = FigureGenerationMethod.IMAGE_MODEL,
            purpose = purpose,
            status = FigureGenerationStatus.NEED_SOURCE,
        ),
    )

    /** 生图结果 → 痕迹终态：幂等命中（未本次出网）记为 CACHED，不冒充 GENERATED。 */
    private fun TutorFigureResult.traceStatus(): FigureGenerationStatus = when (status) {
        TutorFigureStatus.GENERATED ->
            if (generatedNow) FigureGenerationStatus.GENERATED else FigureGenerationStatus.CACHED
        TutorFigureStatus.FAILED -> FigureGenerationStatus.FAILED
        TutorFigureStatus.UNAVAILABLE -> FigureGenerationStatus.UNAVAILABLE
        TutorFigureStatus.NEED_SOURCE -> FigureGenerationStatus.NEED_SOURCE
    }

    /**
     * A2：把这次重绘登记的图挂到当前会话已提交的题面修订上（角色由 trace kind 单源派生）。
     *
     * 使用场景很窄：会话**已经保存**（commit receipt 在）之后学生继续让智能体重绘题面——那
     * 张图应当和采集链的重绘一样被导出取图看见。没有 receipt（绝大多数：讲完才保存）或
     * 引用写入失败时**什么都不做**：附加引用是"最好也有"，绝不能把已经成功、已经付费的
     * 生成结果改判成失败。
     *
     * 挂接口在事务里做 current-revision CAS：题面已被改版时返回 false，晚到图不污染新题面。
     */
    private suspend fun attachGeneratedRedrawToRevision(
        context: Context,
        figureId: String,
        kind: TutorFigureKind,
    ) {
        try {
            val revisionId = context.selectedQuestion?.problemRevisionId ?: context.tutorSessionId
                ?.takeIf(String::isNotBlank)?.let { port.readTutorSession(it)?.commitReceipt?.problemRevisionId }
                ?: return
            val record = port.readCanonicalSourceAsset(figureId) ?: return
            port.attachCleanRedrawAsset(
                revisionId = revisionId,
                asset = record,
                role = kind.visualRole().name,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 附加引用失败不改判生成结果（见方法 KDoc）。
        }
    }

    /** 当前题的草稿（会话 → draftId → draft）；没有会话/草稿/空 id 时 null。 */
    private suspend fun currentDraft(context: Context): ProblemDraftRecord? {
        val sessionId = context.tutorSessionId?.takeIf(String::isNotBlank) ?: return null
        val draftId = port.readTutorSession(sessionId)?.draftId?.takeIf(String::isNotBlank)
            ?: return null
        return port.readProblemDraft(draftId)
    }

    /**
     * D-M M7：咨询工具的**读侧**（ADVISORY_READ）——按节点/题/科目取最近 N 条。
     *
     * 三个作用域与写侧同一套解析（见 [advisoryWrite]）：NODE = terms[0] 代号（D5：只收
     * 代号，原始 id 永不进工具参数）；PROBLEM = 本会话当前题（practice unit 由会话记录解析，
     * 不接受模型给的 id）；SUBJECT = 本会话科目。科目是**披露边界**而非便利过滤：没有科目
     * 上下文（大厅）时是空范围，不是"读全库"。
     *
     * 产出形态与其它读工具一致：ok=true 的 markdown 摘要（含条数），失败一律空范围/错误
     * 结果而不是异常；[TutorToolExecution.resultCount] 供痕迹那行小字用。
     */
    private suspend fun advisoryRead(call: TutorToolCall, context: Context): TutorToolExecution {
        val scope = call.advisoryScope
            ?: if (call.terms.isEmpty()) TutorAdvisoryScope.SUBJECT else TutorAdvisoryScope.NODE
        val subject = context.subject?.takeIf(String::isNotBlank)
        val target: AdvisoryReadTarget = when (scope) {
            TutorAdvisoryScope.NODE -> {
                val codeTerm = call.terms.firstOrNull().orEmpty()
                val registry = context.knowledgeCodeRegistry
                    ?: return emptyScopeRead(call.tool, "这个知识点的教学备注")
                val resolved = registry.resolve(codeTerm)
                    ?: return TutorToolExecution(
                        TutorToolOutcome(
                            tool = call.tool,
                            ok = false,
                            summaryMarkdown = "该代号不在本会话已披露的知识点中，未执行。",
                            errorKind = INVALID_KNOWLEDGE_CODE,
                        ),
                    )
                if (subject == null) {
                    return emptyScopeRead(call.tool, "这个知识点的教学备注")
                }
                AdvisoryReadTarget(
                    knowledgeNodeId = resolved.knowledgeNodeId,
                    practiceUnitId = null,
                    subject = subject,
                    subjectSourceId = null,
                    nodeLabel = resolved.displayName,
                )
            }

            TutorAdvisoryScope.PROBLEM -> {
                val practiceUnitId = currentAdvisoryPracticeUnitId(context)
                    ?: return emptyScopeRead(call.tool, "这道题的教学备注")
                AdvisoryReadTarget(
                    knowledgeNodeId = null,
                    practiceUnitId = practiceUnitId,
                    subject = null,
                    subjectSourceId = null,
                    nodeLabel = ADVISORY_PROBLEM_LABEL,
                )
            }

            TutorAdvisoryScope.SUBJECT -> {
                subject ?: return emptyScopeRead(call.tool, "本科目的教学备注")
                AdvisoryReadTarget(
                    knowledgeNodeId = null,
                    practiceUnitId = null,
                    subject = subject,
                    subjectSourceId = advisoryToolSourceId(TutorAdvisoryScope.SUBJECT, subject),
                    nodeLabel = ADVISORY_SUBJECT_LABEL,
                )
            }
        }
        val rows = port.readTeachingAdvisoriesForTool(
            learnerId = context.learnerId,
            knowledgeNodeId = target.knowledgeNodeId,
            practiceUnitId = target.practiceUnitId,
            subject = target.subject,
            subjectSourceId = target.subjectSourceId,
            limit = ADVISORY_READ_LIMIT,
        )
        if (rows.isEmpty()) {
            return TutorToolExecution(
                outcome = TutorToolOutcome(
                    tool = call.tool,
                    ok = true,
                    summaryMarkdown = "还没有${target.nodeLabel}的教学备注。",
                ),
                resultCount = 0,
            )
        }
        // 节点名回显：行上挂着节点时用名称而不是 id（原始 id 不进结果文本，D5 契约）。
        val nodeNames = port.readKnowledgeNodesByIds(
            rows.mapNotNullTo(linkedSetOf()) { row -> row.knowledgeNodeId },
        ).associate { node -> node.knowledgeNodeId to node.displayName }
        val now = System.currentTimeMillis()
        val body = BudgetedLines(TutorToolOutcome.MAX_TOOL_RESULT_CHARS - TRUNCATION_NOTE_RESERVE_CHARS)
        body.add("教学备注 ${rows.size} 条（最近优先，${advisoryScopeLabel(scope)}）：")
        rows.forEachIndexed { index, row ->
            val label = row.knowledgeNodeId?.let(nodeNames::get)
                ?: if (row.practiceUnitId != null) ADVISORY_PROBLEM_LABEL else target.nodeLabel
            val kind = advisoryKindLabel(row.advisoryKind)
            val payload = row.payloadMarkdown.take(ADVISORY_READ_PAYLOAD_DIGEST_CHARS)
            body.add(
                "${index + 1}. [$kind] $label：$payload" +
                    "（${TutorEvidenceRecency.of(row.createdAtEpochMillis, now)}）",
            )
        }
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = call.tool,
                ok = true,
                summaryMarkdown = body.render(
                    truncationNote = "已截断：另有 ${body.droppedCount} 条未显示。" +
                        "可用更具体的作用域（节点代号或当前题）收窄查询。",
                ),
            ),
            resultCount = rows.size,
        )
    }

    /**
     * D-M M7：咨询工具的**写侧**（ADVISORY_WRITE）——三 kind 限枚举 + 作用域校验 + 稳定键 upsert。
     *
     * "每一参数都校验"（Anthropic《Memory tool》官方口径，计划 §2.3）：kind 是 enum（另在协议
     * 层约束解码）；scope 三选一且各自的目标必须由本地解析——NODE 收代号并核对节点**真实存在
     * 且属于本会话科目**（复用既有 `readKnowledgeNodesByIds` 读口，与证据写入口同一条锚定
     * 判据）；PROBLEM/SUBJECT 的目标来自会话上下文，模型给的 id 一律不接受；payload 有上限，
     * DIFFICULTY_TIER 另限 EASY/MEDIUM/HARD。任一不过 = 结构性拒（模型拿到原因，本地什么都没写）。
     *
     * 稳定键 upsert：source_id 由"作用域 + 目标"确定性派生，命中
     * `(learner_id, source_id, advisory_kind)` 唯一索引即更新旧行——同一条共识反复写不会堆积
     * （curate 语义的存储半边）。
     */
    private suspend fun advisoryWrite(call: TutorToolCall, context: Context): TutorToolExecution {
        val scope = requireNotNull(call.advisoryScope) { "ADVISORY_WRITE scope is contract-enforced" }
        val kind = requireNotNull(call.advisoryKind) { "ADVISORY_WRITE kind is contract-enforced" }
        val payload = requireNotNull(call.payloadMarkdown) {
            "ADVISORY_WRITE payload is contract-enforced"
        }.trim()
        if (kind == TutorAdvisoryKind.DIFFICULTY_TIER) {
            // 难度档的消费方（StudyReviewPlannerService）按 TutorDifficultyTier 解析 payload；
            // 自由文本会被静默忽略——那正是"写了但没人读得懂"的假记录，挡在校验层。
            val tier = runCatching { TutorDifficultyTier.valueOf(payload) }.getOrNull()
                ?: return TutorToolExecution(
                    TutorToolOutcome(
                        tool = call.tool,
                        ok = false,
                        summaryMarkdown = "难度备注的 payload 只能是 EASY、MEDIUM 或 HARD，未执行。",
                        errorKind = INVALID_ADVISORY_PAYLOAD,
                    ),
                )
            // 复用本地枚举的落库名（与既有 DIFFICULTY_TIER 写通道同一形状）。
            return recordAdvisory(
                call = call,
                context = context,
                scope = scope,
                kind = kind,
                payload = tier.name,
            )
        }
        return recordAdvisory(
            call = call,
            context = context,
            scope = scope,
            kind = kind,
            payload = payload,
        )
    }

    /** 解析写/读目标之后的一次落库（upsert）。 */
    private suspend fun recordAdvisory(
        call: TutorToolCall,
        context: Context,
        scope: TutorAdvisoryScope,
        kind: TutorAdvisoryKind,
        payload: String,
    ): TutorToolExecution {
        val subject = context.subject?.takeIf(String::isNotBlank)
        val target: AdvisoryTarget = when (scope) {
            TutorAdvisoryScope.NODE -> {
                if (subject == null) {
                    return emptyScopeWrite(call.tool, ADVISORY_EMPTY_REASON_NO_SUBJECT)
                }
                val registry = context.knowledgeCodeRegistry
                    ?: return emptyScopeWrite(call.tool, ADVISORY_EMPTY_REASON_NO_CODE)
                val resolved = registry.resolve(call.terms.firstOrNull().orEmpty())
                    ?: return TutorToolExecution(
                        TutorToolOutcome(
                            tool = call.tool,
                            ok = false,
                            summaryMarkdown = "该代号不在本会话已披露的知识点中，未执行。",
                            errorKind = INVALID_KNOWLEDGE_CODE,
                        ),
                    )
                val node = port.readKnowledgeNodesByIds(setOf(resolved.knowledgeNodeId)).firstOrNull()
                if (node == null || node.subject != subject) {
                    // 节点不存在或不属于本会话科目：编造/越界的代号没有合法目标（与
                    // KnowledgeEvidenceWriter 的锚定判据同一精神）。
                    return TutorToolExecution(
                        TutorToolOutcome(
                            tool = call.tool,
                            ok = false,
                            summaryMarkdown = "该代号对应的知识点不存在或不在本会话科目内，未执行。",
                            errorKind = INVALID_KNOWLEDGE_CODE,
                        ),
                    )
                }
                AdvisoryTarget(
                    knowledgeNodeId = node.knowledgeNodeId,
                    practiceUnitId = null,
                    sourceId = advisoryToolSourceId(scope, node.knowledgeNodeId),
                    label = "${resolved.code}「${node.displayName}」",
                )
            }

            TutorAdvisoryScope.PROBLEM -> {
                val practiceUnitId = currentAdvisoryPracticeUnitId(context)
                    ?: return emptyScopeWrite(call.tool, ADVISORY_EMPTY_REASON_NO_QUESTION)
                AdvisoryTarget(
                    knowledgeNodeId = null,
                    practiceUnitId = practiceUnitId,
                    sourceId = advisoryToolSourceId(scope, practiceUnitId),
                    label = ADVISORY_PROBLEM_LABEL,
                )
            }

            TutorAdvisoryScope.SUBJECT -> {
                subject ?: return emptyScopeWrite(call.tool, ADVISORY_EMPTY_REASON_NO_SUBJECT)
                AdvisoryTarget(
                    knowledgeNodeId = null,
                    practiceUnitId = null,
                    sourceId = advisoryToolSourceId(scope, subject),
                    label = "$ADVISORY_SUBJECT_LABEL（$subject）",
                )
            }
        }
        val now = System.currentTimeMillis()
        port.upsertTeachingAdvisories(
            listOf(
                TeachingAdvisoryRecord(
                    // 稳定键：PK = (learner, 作用域目标, kind) 的线性化——与唯一索引
                    // `(learner_id, source_id, advisory_kind)` **同冲突面**，所以 REPLACE
                    // 只会替换本 learner 的同一目标行，绝不会因 PK 撞上而删掉别人的行。
                    // 同一目标的重复写因此是"更新同一行"，重试幂等、不堆积。
                    advisoryId = "${context.learnerId}:${target.sourceId}:${kind.name}",
                    learnerId = context.learnerId,
                    practiceUnitId = target.practiceUnitId,
                    knowledgeNodeId = target.knowledgeNodeId,
                    advisoryKind = kind.name,
                    payloadMarkdown = payload,
                    confidence = null,
                    sourceId = target.sourceId,
                    createdAtEpochMillis = now,
                ),
            ),
        )
        return TutorToolExecution(
            outcome = TutorToolOutcome(
                tool = call.tool,
                ok = true,
                summaryMarkdown = "教学备注已记录（${advisoryKindLabel(kind.name)}）：${target.label}。",
            ),
        )
    }

    /**
     * 当前题的 practice unit：与会话记录解析出的 draft 一致——与 NOTEBOOK_WRITE 的
     * `sessionId -> readTutorSession -> draftId` 同一路径，也是 commit 时 `practiceUnitId = draftId`
     * 的口径。会话不存在/没有 draft = 没有当前题（空范围，不是失败）。
     *
     * **边界（不改行为，复核 2026-10-03 P2 登记）**：PROBLEM 目标只验证会话 draftId 非空，
     * **不验证** draft / practice unit 是否仍存在；advisory 表没有指向 practice_unit 的外键，
     * 因此接受"孤儿行"。读侧按 practice unit 过滤，孤儿行只会孤零零地留在表里（没有读者
     * 会把它错配到别的题）。要更强的一致性得给表加 FK 或写前回读 draft——两条都会改变
     * 审计层的语义，不在本批范围。
     */
    private suspend fun currentAdvisoryPracticeUnitId(context: Context): String? =
        context.tutorSessionId?.takeIf(String::isNotBlank)
            ?.let { sessionId -> port.readTutorSession(sessionId)?.draftId }
            ?.takeIf(String::isNotBlank)

    private data class AdvisoryReadTarget(
        val knowledgeNodeId: String?,
        val practiceUnitId: String?,
        val subject: String?,
        val subjectSourceId: String?,
        /** 空结果时的目标措辞（"这个知识点"/"这道题"/"本科目"）。 */
        val nodeLabel: String,
    )

    private data class AdvisoryTarget(
        val knowledgeNodeId: String?,
        val practiceUnitId: String?,
        val sourceId: String,
        val label: String,
    )

    /**
     * 本轮学生客观作答有没有推翻正向判断（研究 `tutor-evidence-gate-research.md` §3.2）。
     *
     * 只数**当前轮**：`restartCycle` 会在同一题上开新一轮重教，上一轮的答错正是
     * 重教的理由；把历史轮次的答错永久计入，学生重教后答对也洗不掉，门就成了
     * 不可达的死门（与档2 修的 0.18 死常数同类）。
     *
     * 无会话上下文（Lobby 派遣 / 测试直调）时不强加核对——没有会话就没有客观作答
     * 可言。读失败会冒泡到 [run] 的 catch 变成 failed outcome，即写不进去，
     * 不会因此误放行。
     */
    private suspend fun objectiveAnswersContradictPositive(context: Context): Boolean {
        val sessionId = context.tutorSessionId?.takeIf(String::isNotBlank) ?: return false
        val correctness = port.observeTutorTurnResponses(sessionId)
            .first()
            .filter { it.cycleOrdinal == context.cycleOrdinal }
            .mapNotNull(TutorTurnResponseRecord::selectionWasCorrect)
        return tutorSessionObjectiveRecord(correctness).contradictsPositiveClaim
    }

    /**
     * 本会话里学生**确实产出过**的文本，供证据锚核对（[MasteryWriteGate.verifiedEvidenceAnchorCount]）。
     *
     * 两个来源，都是本地事实而非模型自报：
     * - 学生消息原文（`tutor_message` 的 STUDENT 行）；
     * - 学生的客观作答（本轮检查题所选选项文本），属于档1 规范里的"可观察行为"。
     *
     * 读失败或没有会话上下文时返回空串：核对函数对空语料返回 0 锚，于是
     * MASTERED 判断被拒——写不进去，不会因读失败而误放行。
     */
    private suspend fun verifiableSessionText(context: Context): String {
        val sessionId = context.tutorSessionId?.takeIf(String::isNotBlank)
        val conversationId = context.conversationId?.takeIf(String::isNotBlank)
        val studentMessages = conversationId
            ?.let { id ->
                port.observeTutorMessages(id)
                    .first()
                    .filter { it.role == STUDENT_MESSAGE_ROLE }
                    .map(TutorMessageRecord::bodyMarkdown)
            }
            .orEmpty()
        val objectiveAnswers = sessionId
            ?.let { id ->
                port.observeTutorTurnResponses(id)
                    .first()
                    .filter { it.cycleOrdinal == context.cycleOrdinal }
                    .mapNotNull(TutorTurnResponseRecord::selectedChoiceMarkdown)
            }
            .orEmpty()
        return (studentMessages + objectiveAnswers).joinToString("\n")
    }
}

/**
 * 字符数上限：咨询工具的读回一次最多 [ADVISORY_READ_LIMIT] 条。取值理由：8 条 ×
 * 单条摘要 140 字符 ≈ 1.2k，加上表头与时间档位仍在 2k 单轮结果预算内；"想拿更多"应由
 * 更具体的作用域收窄查询解决，而不是放大单次结果（数值上限本地定，模型只给语义作用域）。
 */
private const val ADVISORY_READ_LIMIT = 8

/** 读回里单条 payload 的摘要字符数（完整内容留在库里；超出部分不影响模型看到主旨）。 */
private const val ADVISORY_READ_PAYLOAD_DIGEST_CHARS = 140

/** 咨询写/读里"当前题"与"本科目"的本地措辞。 */
private const val ADVISORY_PROBLEM_LABEL = "这道题"
private const val ADVISORY_SUBJECT_LABEL = "本科目"

/** 咨询工具的三种空范围原因（K2a 口径：ok=true 的"没得写/没得读"，不是错误）。 */
private const val ADVISORY_EMPTY_REASON_NO_SUBJECT = "这次对话还没有科目上下文"
private const val ADVISORY_EMPTY_REASON_NO_CODE = "这次对话还没有已披露的知识点"
private const val ADVISORY_EMPTY_REASON_NO_QUESTION = "这次对话没有正在处理的题目"

/** 代号不在本会话已披露集合：协议层结构性拒（与轮次门/MASTERY_UPDATE 同一结果码）。 */
private const val INVALID_KNOWLEDGE_CODE = "invalid_knowledge_code"

/** DIFFICULTY_TIER 的 payload 不是 EASY/MEDIUM/HARD：写侧参数校验拒（不落行）。 */
private const val INVALID_ADVISORY_PAYLOAD = "invalid_advisory_payload"

/** A1 生图：本装配没有生图通道（未配置可用图像模型 / 本构建不可出网）。 */
private const val FIGURE_UNAVAILABLE = "figure_unavailable"

/** A1 生图：通道在但这次没成（出网/解码/落盘失败）。 */
private const val FIGURE_FAILED = "figure_failed"

/**
 * P-11（批次 35 R2 设计 §2.3）：生图引擎失败且**原因不可归属**（诊断带 [UNATTRIBUTED] 前缀，
 * 协调器折设施类 UNAVAILABLE）的稳定结果码。单独成码的失败指认：混进
 * [FIGURE_UNAVAILABLE] 会回喂"通道未配置"（假话），混进 [FIGURE_FAILED] 会让模型去修
 * 一个没有错的 program（R3 §6.6）——两条退化口径都由这一码消灭。学生侧渲染在
 * `tutorToolRefusalText`（core/model，同名字面量一致）。
 */
private const val FIGURE_ENGINE_UNATTRIBUTED = "figure_engine_unattributed"

/**
 * [FIGURE_ENGINE_UNATTRIBUTED] 的结果句（outcome 的本地记录半；模型侧失败形态只看
 * `[失败 <errorKind>]`，见 OpenAiModelTaskAdapters 的工具结果渲染）。口径：不声称通道
 * 缺失、不暗示程序有错、与 [FIGURE_UNAVAILABLE] 同收"未生成配图；不要反复申请"。
 */
private const val FIGURE_ENGINE_UNATTRIBUTED_SUMMARY =
    "本机绘图引擎这次失败且原因无法定位（不是绘图程序的问题），未生成配图；不要反复申请。"

/**
 * 咨询工具的**稳定键**（D-M M7 的 upsert 半边）：作用域 + 目标 ⇒ 恒定的 source_id，
 * 命中 `(learner_id, source_id, advisory_kind)` 唯一索引即更新旧行。对科目作用域，
 * 读侧用同一个函数生成查询键——命名只有这一处出处，读写不可能漂开。
 */
internal fun advisoryToolSourceId(scope: TutorAdvisoryScope, targetKey: String): String =
    "advisory-tool:${scope.name.lowercase()}:$targetKey"

/** 咨询档位 → 模型可见的短标签（未知档位原样回显，不编造）。 */
private fun advisoryKindLabel(kindName: String): String = when (kindName) {
    TeachingAdvisoryRecord.KIND_TEACHING_FOCUS -> "讲法"
    TeachingAdvisoryRecord.KIND_MISCONCEPTION -> "误区"
    TeachingAdvisoryRecord.KIND_DIFFICULTY_TIER -> "难度"
    else -> kindName
}

private fun advisoryScopeLabel(scope: TutorAdvisoryScope): String = when (scope) {
    TutorAdvisoryScope.NODE -> "按知识点"
    TutorAdvisoryScope.PROBLEM -> "按当前题"
    TutorAdvisoryScope.SUBJECT -> "按科目"
}
