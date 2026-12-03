package com.tingyun.smartmistakebook.core.data.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tingyun.smartmistakebook.core.data.readyKnowledgeBaseAvailability
import com.tingyun.smartmistakebook.core.data.study.seedStudyFacts
import com.tingyun.smartmistakebook.core.database.ErrorBookEntrySeedRecord
import com.tingyun.smartmistakebook.core.database.PracticeUnitSeedRecord
import com.tingyun.smartmistakebook.core.database.ProblemRevisionSeedRecord
import com.tingyun.smartmistakebook.core.database.ProblemSeedRecord
import com.tingyun.smartmistakebook.core.database.StudyDbValue
import com.tingyun.smartmistakebook.core.database.StudyDatabaseFactory
import com.tingyun.smartmistakebook.core.database.StudySeedBundle
import com.tingyun.smartmistakebook.core.model.ContentBlock
import com.tingyun.smartmistakebook.core.model.ModelEgressManifest
import com.tingyun.smartmistakebook.core.model.ModelEgressPurpose
import com.tingyun.smartmistakebook.core.model.ModelGatewayEvent
import com.tingyun.smartmistakebook.core.domain.ModelGateway
import com.tingyun.smartmistakebook.core.domain.VisualExecutionEngine
import com.tingyun.smartmistakebook.core.domain.VisualExecutionRequest
import com.tingyun.smartmistakebook.core.domain.VisualExecutionResult
import com.tingyun.smartmistakebook.core.model.DetailedSolutionInput
import com.tingyun.smartmistakebook.core.model.FrozenExportQuestion
import com.tingyun.smartmistakebook.core.model.SolutionBasis
import com.tingyun.smartmistakebook.core.model.solutionQuestionSha256
import com.tingyun.smartmistakebook.core.domain.TutorLocalActionExecutor
import com.tingyun.smartmistakebook.core.model.TutorLocalAction
import com.tingyun.smartmistakebook.core.model.TutorLocalActionRequest
import com.tingyun.smartmistakebook.core.model.TutorLobbyLocalActionOutcome
import com.tingyun.smartmistakebook.core.model.ModelGatewayExecution
import com.tingyun.smartmistakebook.core.model.ModelTaskOutput
import kotlinx.coroutines.flow.flow
import com.tingyun.smartmistakebook.core.model.ModelExecutionLocation
import com.tingyun.smartmistakebook.core.model.ModelPromptPolicyVersions
import com.tingyun.smartmistakebook.core.model.ModelTaskKind
import com.tingyun.smartmistakebook.core.model.ModelTaskRequest
import com.tingyun.smartmistakebook.core.model.ModelTaskStatus
import com.tingyun.smartmistakebook.core.model.ProviderCapabilitySnapshot
import com.tingyun.smartmistakebook.core.model.QuestionDocument
import com.tingyun.smartmistakebook.core.model.FigureGenerationCapabilities
import com.tingyun.smartmistakebook.core.model.FigureGenerationMethod
import com.tingyun.smartmistakebook.core.model.RelatedProblemCandidate
import com.tingyun.smartmistakebook.core.model.SubjectKind
import com.tingyun.smartmistakebook.core.model.ModelEgressDataClass
import com.tingyun.smartmistakebook.core.model.TutorIntentDecision
import com.tingyun.smartmistakebook.core.model.TutorLobbyOutput
import com.tingyun.smartmistakebook.core.model.TutorMemoryPreference
import com.tingyun.smartmistakebook.core.model.TutorLobbyInput
import com.tingyun.smartmistakebook.core.model.TutorMessageIntent
import com.tingyun.smartmistakebook.core.model.TutorRequestedLocalCapability
import com.tingyun.smartmistakebook.core.model.TutorRespondInput
import com.tingyun.smartmistakebook.core.model.TutorRespondOutput
import com.tingyun.smartmistakebook.core.model.TutorToolCall
import com.tingyun.smartmistakebook.core.model.TutorToolName
import com.tingyun.smartmistakebook.core.model.TutorToolRequestsOutput
import com.tingyun.smartmistakebook.core.data.model.TutorFigureGenerator
import com.tingyun.smartmistakebook.core.data.model.TutorFigureRequest
import com.tingyun.smartmistakebook.core.data.model.TutorFigureResult
import com.tingyun.smartmistakebook.core.data.model.TutorFigureStatus
import com.tingyun.smartmistakebook.core.model.TutorToolRoundResult
import com.tingyun.smartmistakebook.core.data.study.RoomTutorToolRunner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 工具环协议行为测试（spec model-intent-routing §3.1）：假网关第 1 轮返回
 * toolRequests、本地执行后第 2 轮返回最终回答——断言执行器被调用、派遣两次、
 * 终态正确；以及模型在工具轮配额用尽后仍不作答时
 * 必须快速失败，绝不允许违规输出变成 SUCCEEDED。
 */
@RunWith(AndroidJUnit4::class)
class RoomModelTaskToolLoopInstrumentedTest {

    private val provider = ProviderCapabilitySnapshot(
        providerId = "tool-loop-provider",
        providerDisplayName = "工具环测试模型",
        modelId = "tool-loop-model-v1",
        supportedTasks = setOf(ModelTaskKind.TUTOR_LOBBY),
        supportsImageInput = false,
        supportsStructuredOutput = true,
        supportsStreaming = false,
        executionLocation = ModelExecutionLocation.LOCAL_NO_EGRESS,
    )

    /**
     * 同一个模型服务题轮派遣。轮预算那条用例必须在题轮上跑（见该用例的 KDoc）：
     * 只有题轮的披露集合可能覆盖错题本条目标题所属的那一类。
     */
    private val respondProvider = provider.copy(
        supportedTasks = setOf(ModelTaskKind.TUTOR_RESPOND),
    )

    private class ScriptedGateway(
        private val provider: ProviderCapabilitySnapshot,
        private val script: List<ModelTaskOutput>,
    ) : ModelGateway {
        val dispatchCount: Int
            get() = dispatchLog.size
        val dispatchLog = mutableListOf<ModelTaskRequest>()

        override suspend fun capabilities(): ProviderCapabilitySnapshot = provider

        override fun execute(execution: ModelGatewayExecution): Flow<ModelGatewayEvent> = flow {
            val index = dispatchLog.size
            dispatchLog += execution.request
            emit(ModelGatewayEvent.Started(provider))
            emit(ModelGatewayEvent.Completed(script[index]))
        }
    }

    private fun request(provider: ProviderCapabilitySnapshot = this.provider): ModelTaskRequest {
        val input = com.tingyun.smartmistakebook.core.model.TutorLobbyInput(
            conversationId = "tool-loop-conversation",
            messageOrdinal = 1,
            studentMessage = "帮我看看错题本里有没有二次函数的题",
        )
        val manifest = if (provider.executionLocation == ModelExecutionLocation.EXTERNAL_PROVIDER) {
            ModelEgressManifest(
                authorizationId = "authorization:tool-loop-test",
                subjectId = input.conversationId,
                purpose = ModelEgressPurpose.TUTORING,
                authorizedTaskKinds = setOf(ModelTaskKind.TUTOR_LOBBY),
                providerId = provider.providerId,
                modelId = provider.modelId,
                providerConfigurationVersion = provider.providerConfigurationVersion,
                promptPolicyVersion = ModelPromptPolicyVersions.TUTOR_LOBBY,
                approvedAtEpochMillis = 1_000L,
                assets = emptyList(),
                disclosedData = ModelEgressManifest.TUTOR_LOBBY_DISCLOSURE,
                allowsTutorToolQuestionContext = true,
            )
        } else {
            null
        }
        return ModelTaskRequest(
            requestId = "tutor-lobby:tool-loop-test",
            input = input,
            occurredAtEpochMillis = 1_000L,
            egressManifest = manifest,
        )
    }

    /** 带候选题的追问，用来检查错题检索结果的逐轮回传。 */
    private fun questionRoundRequest(): ModelTaskRequest {
        val input = TutorRespondInput(
            sessionId = "tool-loop-session",
            draftRevisionNumber = 1,
            subject = "MATH",
            questionDocument = QuestionDocument(
                id = "question-tool-loop",
                blocks = listOf(ContentBlock.Paragraph("stem-tool-loop", "求函数的最值。")),
            ),
            relevantLearningEvidence = emptyList(),
            projectionIsCurrent = true,
            responseOrdinal = 1,
            cycleOrdinal = 1,
            turnOrdinal = 1,
            studentMessage = "帮我看看错题本里有没有二次函数的题",
            priorMessages = emptyList(),
            requestedMove = null,
            boundQuestionCandidates = listOf(boundCandidate()),
        )
        return ModelTaskRequest(
            requestId = "tutor-respond:tool-loop-budget",
            input = input,
            occurredAtEpochMillis = 1_000L,
            egressManifest = null,
        )
    }

    private fun boundCandidate() = RelatedProblemCandidate(
        problemId = "problem-menu",
        problemRevisionId = "revision-menu",
        subject = SubjectKind.MATH,
        title = "二次函数综合题",
        questionDocument = QuestionDocument(
            id = "question-menu",
            blocks = listOf(ContentBlock.Paragraph("stem-menu", "求二次函数的最值。")),
        ),
    )

    private fun respondFinalAnswerOutput() = TutorRespondOutput(
        sessionId = "tool-loop-session",
        draftRevisionNumber = 1,
        questionDocumentId = "question-tool-loop",
        responseOrdinal = 1,
        cycleOrdinal = 1,
        turnOrdinal = 1,
        messageMarkdown = "错题本里有 3 道二次函数相关错题。",
        solutionRevealed = false,
        intentDecision = TutorIntentDecision(
            intent = TutorMessageIntent.MISTAKE_NOTEBOOK_LOOKUP,
            confidence = 0.9,
            explicitActionRequest = true,
            memoryPreference = TutorMemoryPreference.UNCHANGED,
            requestedLocalCapability = TutorRequestedLocalCapability.READ_MISTAKE_NOTEBOOK,
        ),
        modelVersion = "tool-loop-model-v1",
    )

    private fun toolRequestOutput() = TutorToolRequestsOutput(
        intentDecision = TutorIntentDecision(
            intent = TutorMessageIntent.MISTAKE_NOTEBOOK_LOOKUP,
            confidence = 0.9,
            explicitActionRequest = true,
            memoryPreference = TutorMemoryPreference.UNCHANGED,
            requestedLocalCapability = TutorRequestedLocalCapability.READ_MISTAKE_NOTEBOOK,
            lookupTerms = listOf("二次函数"),
        ),
        calls = listOf(
            TutorToolCall(
                tool = TutorToolName.NOTEBOOK_READ,
                rationale = "学生想找二次函数相关错题",
                terms = listOf("二次函数"),
            ),
        ),
        modelVersion = "tool-loop-model-v1",
    )

    private fun finalAnswerOutput() = TutorLobbyOutput(
        conversationId = "tool-loop-conversation",
        messageOrdinal = 1,
        messageMarkdown = "错题本里有 2 道二次函数相关错题。",
        intentDecision = TutorIntentDecision(
            intent = TutorMessageIntent.MISTAKE_NOTEBOOK_LOOKUP,
            confidence = 0.9,
            explicitActionRequest = true,
            memoryPreference = TutorMemoryPreference.UNCHANGED,
            requestedLocalCapability = TutorRequestedLocalCapability.READ_MISTAKE_NOTEBOOK,
        ),
        modelVersion = "tool-loop-model-v1",
    )

    @Test
    fun notebookPageLargerThanTheFormerRoundBudgetReachesTheNextDispatchInFull() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "tool-loop-round-budget-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            seedStudyFacts(context, database, databaseName, longTitledSeed(count = 18))
            val gateway = ScriptedGateway(
                respondProvider,
                listOf(toolRequestOutput().let { round ->
                    round.copy(calls = listOf(round.calls.single().copy(parameters = mapOf("limit" to "18"))))
                }, respondFinalAnswerOutput()),
            )
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            repository.execute(questionRoundRequest()).toList()

            val second = gateway.dispatchLog[1].input as TutorRespondInput
            val page = requireNotNull(second.toolRoundResults.single().outcomes.single().dataJson)
            assertTrue(page.length > TutorToolRoundResult.MAX_TOOL_ROUND_RESULT_CHARS)
            val items = parseObject(page).getValue("items").jsonArray
            val expectedIds = (1..18).map { "budget-entry-$it" }.toSet()
            assertEquals(expectedIds, items.map { it.jsonObject.getValue("entryId").jsonPrimitive.content }.toSet())
            assertTrue(OpenAiModelTaskAdapters.prompt(second).contains(page))
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun aLobbyNotebookLookupDeclaresRetrievedEntriesInTheNextDispatch() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "tool-loop-lobby-notebook-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            seedStudyFacts(context, database, databaseName, longTitledSeed())
            val external = provider.copy(executionLocation = ModelExecutionLocation.EXTERNAL_PROVIDER)
            val gateway = ScriptedGateway(external, listOf(toolRequestOutput(), finalAnswerOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            val completed = repository.execute(request(external)).toList().last()
            assertEquals(completed.failure?.message, ModelTaskStatus.SUCCEEDED, completed.status)
            val first = gateway.dispatchLog.first()
            val second = gateway.dispatchLog.last()
            val outcome = (second.input as TutorLobbyInput).toolRoundResults.single().outcomes.single()
            assertEquals(TutorToolName.NOTEBOOK_READ, outcome.tool)
            assertTrue(outcome.ok)
            assertTrue(outcome.summaryMarkdown.contains("二次函数综合题"))
            assertEquals(3, parseObject(requireNotNull(outcome.dataJson)).getValue("items").jsonArray.size)
            assertFalse(ModelEgressDataClass.RELATED_QUESTION_CANDIDATES in requireNotNull(first.egressManifest).disclosedData)
            assertTrue(ModelEgressDataClass.RELATED_QUESTION_CANDIDATES in requireNotNull(second.egressManifest).disclosedData)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    private fun longTitledSeed(count: Int = 3): StudySeedBundle {
        val longTitle = "二次函数综合题".repeat(200)
        return StudySeedBundle(
            problems = (1..count).map { index ->
                ProblemSeedRecord("budget-problem-$index", "budget-fingerprint-$index", "MATH", 1_000)
            },
            revisions = (1..count).map { index ->
                ProblemRevisionSeedRecord(
                    revisionId = "budget-revision-$index",
                    problemId = "budget-problem-$index",
                    revisionNumber = 1,
                    title = longTitle,
                    problemMarkdown = "求函数的最值。",
                    answerSpecId = "budget-answer-$index",
                    answerSpecSnapshot = "最值",
                    answerVerificationStatus = StudyDbValue.VerificationStatus.VERIFIED,
                    sourceType = "IMPORT",
                    sourceReference = null,
                    contentFingerprint = "budget-revision-fingerprint-$index",
                    createdAtEpochMillis = 2_000,
                )
            },
            practiceUnits = (1..count).map { index ->
                PracticeUnitSeedRecord(
                    practiceUnitId = "budget-unit-$index",
                    problemId = "budget-problem-$index",
                    problemRevisionId = "budget-revision-$index",
                    unitKey = "whole",
                    unitKind = "WHOLE",
                    title = longTitle,
                    promptMarkdown = "求最值。",
                    estimatedSeconds = 120,
                    createdAtEpochMillis = 3_000,
                )
            },
            errorBookEntries = (1..count).map { index ->
                ErrorBookEntrySeedRecord(
                    entryId = "budget-entry-$index",
                    practiceUnitId = "budget-unit-$index",
                    problemId = "budget-problem-$index",
                    currentRevisionId = "budget-revision-$index",
                    sourceKey = "budget-source-$index",
                    acceptedAtEpochMillis = 4_000,
                    updatedAtEpochMillis = 4_000,
                )
            },
        )
    }

    @Test
    fun detailedSolutionReceivesItsCalculationResultBeforeItIsSaved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "detailed-calculation-${System.nanoTime()}.db"
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val question = QuestionDocument("q", blocks = listOf(ContentBlock.Paragraph("stem", "1+1=?")))
            val basis = SolutionBasis("rev", solutionQuestionSha256(question, emptyList()))
            val input = DetailedSolutionInput(FrozenExportQuestion(1, "entry", basis, question))
            val request = ModelTaskRequest(requestId = "calculation-test", input = input, occurredAtEpochMillis = 1_000L,
                agentConsentGranted = true)
            val round = OpenAiModelTaskAdapters.parse(parseObject(
                """{"toolRequests":[{"tool":"RUN_JAVASCRIPT","terms":[],"rationale":"核验加法","script":"return 1+1;"}]}""",
            ), input, "model")
            val answer = OpenAiModelTaskAdapters.parse(parseObject(
                """{"finalAnswerMarkdown":"2","steps":[{"type":"paragraph","markdown":"1+1=2"}],"toolRequests":[]}""",
            ), input, "model")
            val gateway = ScriptedGateway(provider.copy(supportedTasks = setOf(input.kind),
                executionLocation = ModelExecutionLocation.EXTERNAL_PROVIDER), listOf(round, answer))
            var executions = 0
            val engine = object : VisualExecutionEngine {
                override suspend fun execute(request: VisualExecutionRequest): VisualExecutionResult {
                    executions++
                    return VisualExecutionResult.Computed("""{"kind":"complete","consumed":0,"value":2,"stateUpdated":false}""")
                }
                override fun close() = Unit
            }
            val repository = RoomModelTaskRepository(database = database, gateway = gateway, clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(), visualEngine = engine)
            val result = repository.execute(request).toList().last()
            assertEquals(result.failure?.message, ModelTaskStatus.SUCCEEDED, result.status)
            assertEquals(answer, result.output)
            assertEquals(1, executions)
            val inputs = gateway.dispatchLog.map { it.input as DetailedSolutionInput }
            assertEquals(listOf(TutorToolName.RUN_JAVASCRIPT), inputs.first().toolDeclarations)
            assertEquals("2", inputs.last().toolRoundResults.single().outcomes.single().dataJson)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun toolRequestRoundExecutesLocalToolsThenAnswers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "tool-loop-protocol-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway = ScriptedGateway(provider, listOf(toolRequestOutput(), finalAnswerOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            val snapshots = repository.execute(request())
                .toList()

            val final = snapshots.last()
            assertEquals(ModelTaskStatus.SUCCEEDED, final.status)
            assertTrue(final.output is TutorLobbyOutput)
            assertEquals(2, gateway.dispatchCount)
            assertEquals(1, repository.toolRunner.executedCallCount)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun actionOnlyRoundsStopAdvertisingAtTheSharedRoundLimit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "action-only-budget-${System.nanoTime()}.db"
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val rounds = (1..TutorToolRoundResult.MAX_TOOL_ROUNDS).map { ordinal ->
                toolRequestOutput().copy(
                    calls = emptyList(),
                    localActions = listOf(TutorLocalActionRequest(
                        TutorLocalAction.OPEN_PROBLEM, callId = "open-$ordinal",
                    )),
                )
            }
            val gateway = ScriptedGateway(provider, rounds + finalAnswerOutput())
            val repository = RoomModelTaskRepository(
                database = database, gateway = gateway,
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
                localActionExecutor = TutorLocalActionExecutor { command ->
                    TutorLobbyLocalActionOutcome(
                        command.request.action.actionId, "SUCCEEDED", "已经打开错题本。",
                        callId = command.request.callId, ok = true,
                    )
                },
            )
            val completed = repository.execute(request()).toList().last()
            assertEquals(ModelTaskStatus.SUCCEEDED, completed.status)
            assertEquals(TutorToolRoundResult.MAX_TOOL_ROUNDS + 1, gateway.dispatchCount)
            val finalInput = gateway.dispatchLog.last().input as TutorLobbyInput
            assertEquals(TutorToolRoundResult.MAX_TOOL_ROUNDS, finalInput.toolRoundsUsed)
            assertTrue(finalInput.toolRoundResults.isEmpty())
            assertEquals(minOf(TutorToolRoundResult.MAX_TOOL_ROUNDS, TutorLobbyInput.MAX_LOCAL_ACTION_OUTCOMES), finalInput.localActionOutcomes.size)
            val capabilities = com.tingyun.smartmistakebook.core.model.TutorCapabilitySnapshot.forRound(finalInput)
            assertTrue(capabilities.tools.isEmpty())
            assertTrue(capabilities.localActions.isEmpty())
            assertFalse(OpenAiModelProtocol.declaresNativeTools(finalInput))
            assertTrue(com.tingyun.smartmistakebook.core.model.TutorCapabilitySnapshot.forRound(
                gateway.dispatchLog[gateway.dispatchLog.lastIndex - 1].input,
            ).localActions.isNotEmpty())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun actionRoundFeedsEveryActualReceiptAndLetsOpenConsumeTheSavedEntry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "action-round-results-${System.nanoTime()}.db"
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val actions = listOf(
                TutorLocalActionRequest(TutorLocalAction.SAVE_TO_NOTEBOOK, callId = "save"),
                TutorLocalActionRequest(TutorLocalAction.OPEN_PROBLEM,
                    mapOf("entryId" to "entry-saved"), callId = "open"),
                TutorLocalActionRequest(TutorLocalAction.OPEN_PROBLEM,
                    mapOf("entryId" to "invented-entry"), callId = "unknown"),
                TutorLocalActionRequest(TutorLocalAction.OPEN_PROBLEM, callId = "no-window"),
            )
            val round = toolRequestOutput().copy(calls = emptyList(), localActions = actions)
            val gateway = ScriptedGateway(provider, listOf(round, finalAnswerOutput()))
            val executions = mutableListOf<com.tingyun.smartmistakebook.core.domain.TutorLocalActionCommand>()
            val repository = RoomModelTaskRepository(
                database = database, gateway = gateway,
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
                localActionExecutor = TutorLocalActionExecutor { command ->
                    executions += command
                    val ok = command.request.callId != "no-window"
                    TutorLobbyLocalActionOutcome(
                        kind = command.request.action.actionId,
                        decision = if (ok) "SUCCEEDED" else "FAILED", ok = ok,
                        detail = if (ok) "已执行" else "导航窗口不可用",
                        callId = command.request.callId,
                        artifactId = "entry-saved".takeIf { ok },
                    )
                },
            )
            val completed = repository.execute(request()).toList().last()
            assertEquals(ModelTaskStatus.SUCCEEDED, completed.status)
            assertEquals(2, gateway.dispatchCount)
            assertEquals(listOf("save", "open", "no-window"), executions.map { it.request.callId })
            assertEquals("entry-saved", executions[1].context.libraryProblemId)
            assertEquals("entry-saved", executions[2].context.libraryProblemId)
            val feedback = (gateway.dispatchLog[1].input as TutorLobbyInput).localActionOutcomes
            assertEquals(listOf("save", "open", "unknown", "no-window"), feedback.map { it.callId })
            assertEquals(listOf(true, true, false, false), feedback.map { it.ok })
            assertTrue(requireNotNull(feedback[2].detail).contains("不在本轮"))
            assertEquals("导航窗口不可用", feedback[3].detail)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun nativeActionSurvivesWhenTheFinalAnswerDoesNotRepeatIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "native-action-completion-${System.nanoTime()}.db"
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val nativeAction = OpenAiModelProtocol.parseResponse(
                responseBody = """
                    {"choices":[{"message":{"content":null,"tool_calls":[
                      {"id":"export-1","type":"function","function":{"name":"START_EXPORT",
                       "arguments":"{\"templateId\":\"practice_sheet\",\"columnCount\":2}"}}
                    ]}}]}
                """.trimIndent(),
                input = request().input,
                modelVersion = "tool-loop-model-v1",
            )
            val gateway = ScriptedGateway(provider, listOf(nativeAction, finalAnswerOutput()))
            val repository = RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )

            val completed = repository.execute(request()).toList().last()
            assertEquals(ModelTaskStatus.SUCCEEDED, completed.status)
            assertEquals(0, repository.toolRunner.executedCallCount)
            val persisted = checkNotNull(database.readModelTask(request().requestId))
            val output = persisted.output as TutorLobbyOutput
            val encoded = Json.encodeToJsonElement(TutorLobbyOutput.serializer(), output).jsonObject
            assertEquals(
                Json.parseToJsonElement(
                    """[{"action":"START_EXPORT","parameters":{"templateId":"practice_sheet","columnCount":"2"},"callId":"export-1"}]""",
                ),
                encoded["requestedLocalActions"] ?: JsonArray(emptyList()),
            )
            assertTrue("模型最终答复没有重复提出动作", output.localActions.isEmpty())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun repeatedActionsAcrossToolRoundsAreHandedOffOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "repeated-action-completion-${System.nanoTime()}.db"
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val action = com.tingyun.smartmistakebook.core.model.TutorLocalActionRequest(
                com.tingyun.smartmistakebook.core.model.TutorLocalAction.OPEN_PROBLEM,
            )
            val round = toolRequestOutput().copy(localActions = listOf(action))
            val gateway = ScriptedGateway(
                provider,
                listOf(round, round.copy(calls = emptyList()), finalAnswerOutput()),
            )
            val repository = RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )

            val completed = repository.execute(request()).toList().last()
            assertEquals(ModelTaskStatus.SUCCEEDED, completed.status)
            val output = checkNotNull(database.readModelTask(request().requestId)).output as TutorLobbyOutput
            val encoded = Json.encodeToJsonElement(TutorLobbyOutput.serializer(), output).jsonObject
            assertEquals(
                Json.parseToJsonElement("""[{"action":"OPEN_PROBLEM"}]"""),
                encoded["requestedLocalActions"] ?: JsonArray(emptyList()),
            )
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun secondDispatchCarriesRoundResultsAndNonEmptyDeclarations() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "tool-loop-carrier-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway = ScriptedGateway(provider, listOf(toolRequestOutput(), finalAnswerOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            repository.execute(request()).toList()

            assertEquals("应派遣两轮", 2, gateway.dispatchLog.size)
            val second = gateway.dispatchLog[1].input as TutorLobbyInput
            assertTrue("第二轮应携带首轮结果", second.toolRoundResults.isNotEmpty())
            assertEquals(1, second.toolRoundResults[0].roundOrdinal)
            assertEquals(TutorToolName.NOTEBOOK_READ, second.toolRoundResults[0].outcomes[0].tool)
            assertTrue("第二轮声明集非空", second.toolDeclarations.isNotEmpty())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    // ---- Plan 复用 Respond 工具环（D8）+ 大厅全工具面（D7）----

    private val planProvider = provider.copy(supportedTasks = setOf(ModelTaskKind.TUTOR_PLAN))

    private fun planRequest(requestId: String): ModelTaskRequest = ModelTaskRequest(
        requestId = requestId,
        input = com.tingyun.smartmistakebook.core.model.TutorPlanInput(
            sessionId = "plan-loop-session",
            draftRevisionNumber = 1,
            subject = "MATH",
            questionDocument = QuestionDocument(
                id = "question-plan",
                blocks = listOf(ContentBlock.Paragraph("stem-plan", "求二次函数的最值。")),
            ),
            relevantLearningEvidence = emptyList(),
            projectionIsCurrent = true,
            toolDeclarations = com.tingyun.smartmistakebook.core.domain.TUTOR_TOOL_DECLARATIONS.toList(),
            knowledgeCodes = listOf(
                com.tingyun.smartmistakebook.core.model.TutorKnowledgeCode(
                    knowledgeNodeId = "kc-plan",
                    displayName = "二次函数",
                    role = com.tingyun.smartmistakebook.core.model.TutorKnowledgeCodeRole.RETRIEVAL_CANDIDATE,
                ),
            ),
        ),
        occurredAtEpochMillis = 1_000,
        egressManifest = null,
    )

    private fun planKnowledgeReadRequest() = com.tingyun.smartmistakebook.core.model.TutorToolRequestsOutput(
        intentDecision = com.tingyun.smartmistakebook.core.model.TutorIntentDecision(
            intent = com.tingyun.smartmistakebook.core.model.TutorMessageIntent.CURRENT_QUESTION_HELP,
            confidence = 0.95,
            explicitActionRequest = false,
            memoryPreference = com.tingyun.smartmistakebook.core.model.TutorMemoryPreference.UNCHANGED,
            requestedLocalCapability = com.tingyun.smartmistakebook.core.model.TutorRequestedLocalCapability.NONE,
        ),
        calls = listOf(
            TutorToolCall(
                tool = TutorToolName.KNOWLEDGE_READ,
                rationale = "学生问二次函数最值，查一下相关知识点",
                terms = listOf("二次函数"),
            ),
        ),
        modelVersion = "tool-loop-model-v1",
    )

    private fun planFinalOutput() = com.tingyun.smartmistakebook.core.model.TutorPlanOutput(
        sessionId = "plan-loop-session",
        draftRevisionNumber = 1,
        questionDocumentId = "question-plan",
        plan = com.tingyun.smartmistakebook.core.model.TutorTurnPlan(
            openingMarkdown = "先看清这道二次函数的结构。",
            solutionMarkdown = "完整讲解：配方后求最值。",
            alternateMethodMarkdown = "另一种方法：用顶点式直接读最值。",
            difficultyReasonMarkdown = "难点在对称轴的确定。",
            targetedEvidenceLabels = emptyList(),
            inferredKnowledgeLabels = listOf("二次函数"),
        ),
        modelVersion = "tool-loop-model-v1",
    )

    private fun planJsFigureRequest(program: String) =
        com.tingyun.smartmistakebook.core.model.TutorToolRequestsOutput(
            intentDecision = com.tingyun.smartmistakebook.core.model.TutorIntentDecision(
                intent = com.tingyun.smartmistakebook.core.model.TutorMessageIntent.CURRENT_QUESTION_HELP,
                confidence = 0.95,
                explicitActionRequest = false,
                memoryPreference = com.tingyun.smartmistakebook.core.model.TutorMemoryPreference.UNCHANGED,
                requestedLocalCapability = com.tingyun.smartmistakebook.core.model.TutorRequestedLocalCapability.NONE,
            ),
            calls = listOf(
                TutorToolCall(
                    tool = TutorToolName.GENERATE_FIGURE,
                    rationale = "数轴关系简单，用本机 JS 画更清楚",
                    figureKind = com.tingyun.smartmistakebook.core.model.TutorFigureKind.GENERATE_PROCESS,
                    figureDescription = "数轴标出 2 和 4",
                    figureMethod = FigureGenerationMethod.JS,
                    figureProgram = program,
                ),
            ),
            modelVersion = "tool-loop-model-v1",
        )

    @Test
    fun aPlanRoundExecutesAJsFigureCallThroughTheRealRepository() = runBlocking {
        // 智能体"调用不了 JS"的生产接线回归：能力快照必须折进本轮（工具广告面含 JS），
        // 工具轮必须放行 method=JS，执行器必须把独立 program 原样交给生成器。
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "plan-loop-js-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val jsCapabilities = FigureGenerationCapabilities(
                availableMethods = setOf(FigureGenerationMethod.JS),
            )
            val jsProgram = "visualSdk.axis({x0: 0, y0: 0, x1: 10, y1: 0});"
            val figureRequests = mutableListOf<TutorFigureRequest>()
            val generator = object : TutorFigureGenerator {
                override suspend fun generate(request: TutorFigureRequest): TutorFigureResult {
                    figureRequests += request
                    return TutorFigureResult(
                        figureId = "asset-js-loop",
                        status = TutorFigureStatus.GENERATED,
                        operationId = "op-js-loop",
                    )
                }

                override fun supports(method: FigureGenerationMethod): Boolean = true
            }
            val gateway = ScriptedGateway(
                planProvider,
                listOf(planJsFigureRequest(jsProgram), planFinalOutput()),
            )
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
                figureGenerator = generator,
                figureCapabilities = { jsCapabilities },
            )

            val snapshots = repository.execute(planRequest("tutor-plan:js")).toList()

            assertEquals(ModelTaskStatus.SUCCEEDED, snapshots.last().status)
            assertEquals("工具轮 + 终答各派遣一次", 2, gateway.dispatchCount)
            val dispatchedInput = gateway.dispatchLog.first().input
                as com.tingyun.smartmistakebook.core.model.TutorPlanInput
            assertEquals(
                setOf(FigureGenerationMethod.JS),
                dispatchedInput.figureGenerationCapabilities?.availableMethods,
            )
            assertTrue(
                "GENERATE_FIGURE 必须在首轮广告面",
                TutorToolName.GENERATE_FIGURE in dispatchedInput.toolDeclarations.toSet(),
            )
            val request = figureRequests.single()
            assertEquals(FigureGenerationMethod.JS, request.method)
            assertEquals(jsProgram, request.program)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun aFailedJsProgramIsDiagnosedRepairedAndReturnedAsALocalFigure() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "plan-loop-js-repair-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val broken = "const visual = { prepare() { return []; }, render() { throw Error('bad scene'); } };"
            val repaired = "const visual = { prepare() { return []; }, render(input) { return {schemaVersion:1}; } };"
            val diagnostic = "INVALID_SCENE: SCENE_FIELD_UNKNOWN root.stroke.color"
            val figureRequests = mutableListOf<TutorFigureRequest>()
            val generator = object : TutorFigureGenerator {
                override fun supports(method: FigureGenerationMethod) = method == FigureGenerationMethod.JS
                override suspend fun generate(request: TutorFigureRequest): TutorFigureResult {
                    figureRequests += request
                    return if (figureRequests.size == 1) {
                        TutorFigureResult(null, TutorFigureStatus.FAILED, diagnostics = diagnostic)
                    } else {
                        TutorFigureResult("asset-js-repaired", TutorFigureStatus.GENERATED)
                    }
                }
            }
            val final = planFinalOutput().let { output ->
                output.copy(plan = output.plan.copy(
                    openingMarkdown = "修正后用图解释数轴关系。\n\n[[figure:asset-js-repaired]]",
                ))
            }
            val gateway = ScriptedGateway(
                planProvider,
                listOf(planJsFigureRequest(broken), planJsFigureRequest(repaired), final),
            )
            val repository = RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
                figureGenerator = generator,
                figureCapabilities = {
                    FigureGenerationCapabilities(availableMethods = setOf(FigureGenerationMethod.JS))
                },
            )
            val snapshots = repository.execute(planRequest("tutor-plan:js-repair")).toList()
            assertEquals(ModelTaskStatus.SUCCEEDED, snapshots.last().status)
            assertEquals(3, gateway.dispatchCount)
            assertEquals(listOf(broken, repaired), figureRequests.map { it.program })
            assertEquals(figureRequests[0].description, figureRequests[1].description)
            assertEquals(figureRequests[0].parentOperationId, figureRequests[1].parentOperationId)
            listOf(false, true).forEach { native ->
                val body = OpenAiModelProtocol.requestBody(
                    modelId = "test-model",
                    input = gateway.dispatchLog[1].input,
                    images = emptyList(),
                    enableNativeTools = native,
                )
                assertTrue(body.contains(diagnostic))
                assertTrue(body.contains("修改 program"))
            }
            val third = gateway.dispatchLog[2].input as com.tingyun.smartmistakebook.core.model.TutorPlanInput
            assertTrue(third.toolRoundResults.last().outcomes.single().ok)
            assertTrue(third.toolRoundResults.last().outcomes.single().summaryMarkdown
                .contains("[[figure:asset-js-repaired]]"))
            val output = snapshots.last().output as com.tingyun.smartmistakebook.core.model.TutorPlanOutput
            assertTrue(output.plan.openingMarkdown.contains("[[figure:asset-js-repaired]]"))
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun aPlanRoundAnswersDirectlyWithoutAnyToolCalls() = runBlocking {
        // D8 直通路径：Plan 0 次工具调用 → 一轮终答，声明集不改变既有行为。
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "plan-loop-direct-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway = ScriptedGateway(planProvider, listOf(planFinalOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            val snapshots = repository.execute(planRequest("tutor-plan:direct")).toList()

            val final = snapshots.last()
            assertEquals(ModelTaskStatus.SUCCEEDED, final.status)
            assertTrue(final.output is com.tingyun.smartmistakebook.core.model.TutorPlanOutput)
            assertEquals("直通路径只派遣一轮", 1, gateway.dispatchCount)
            assertEquals(0, repository.toolRunner.executedCallCount)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun aPlanRoundRunsOneKnowledgeReadThenAnswers() = runBlocking {
        // D8 工具路径：Plan 一轮 KNOWLEDGE_READ → 结果与赋码后的代号集写回第二轮输入。
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "plan-loop-kread-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway = ScriptedGateway(planProvider, listOf(planKnowledgeReadRequest(), planFinalOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            val snapshots = repository.execute(planRequest("tutor-plan:kread")).toList()

            val final = snapshots.last()
            assertEquals(ModelTaskStatus.SUCCEEDED, final.status)
            assertTrue(final.output is com.tingyun.smartmistakebook.core.model.TutorPlanOutput)
            assertEquals("应派遣两轮", 2, gateway.dispatchCount)
            assertEquals(1, repository.toolRunner.executedCallCount)

            val second = gateway.dispatchLog[1].input as com.tingyun.smartmistakebook.core.model.TutorPlanInput
            assertTrue("第二轮应携带工具轮结果", second.toolRoundResults.isNotEmpty())
            val outcome = second.toolRoundResults[0].outcomes.single()
            assertEquals(TutorToolName.KNOWLEDGE_READ, outcome.tool)
            // 空知识库：KNOWLEDGE_READ 正常返回"没有匹配"（不是场景拒、不是 no_subject）。
            assertTrue(outcome.ok)
            val precoded = second.knowledgeCodes.single { entry -> entry.knowledgeNodeId == "kc-plan" }
            assertEquals(
                "预披露条目在派生前已赋码（K1）",
                "K1",
                precoded.code,
            )
            // 插眼 8（裁决 22 修订二）：会话代号表显式含本科「未分类」兜底桶——
            // 桶拿下一个空闲号（K2），且节点确实已创建（MODEL_CANDIDATE，不进召回面）。
            val bucket = second.knowledgeCodes.single { entry ->
                entry.knowledgeNodeId == "pseudo:MATH"
            }
            assertEquals("K2", bucket.code)
            assertEquals(
                com.tingyun.smartmistakebook.core.model.TutorKnowledgeCodeRole.UNCLASSIFIED_BUCKET,
                bucket.role,
            )
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun aLobbyRoundSecondDispatchDeclaresEveryReadyTool() = runBlocking {
        // D7 大厅全工具面：第二轮输入的声明集是同一页的**就绪**工具。
        // PRD-06：测试 provider 的 supportsImageInput=false（没有可用的图像后端），
        // 因此 GENERATE_FIGURE 不在广告里；知识材料在本用例 ready，KNOWLEDGE_READ 仍在。
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "lobby-five-tools-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway =
                ScriptedGateway(provider, listOf(toolRequestOutput(), finalAnswerOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            repository.execute(request()).toList()

            val second = gateway.dispatchLog[1].input as TutorLobbyInput
            val unavailable = setOf(TutorToolName.GENERATE_FIGURE, TutorToolName.READ_FIGURE, TutorToolName.RUN_JAVASCRIPT)
            assertEquals(com.tingyun.smartmistakebook.core.domain.TUTOR_TOOL_DECLARATIONS - unavailable,
                second.toolDeclarations.toSet())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun aLobbyRoundMasteryReadReachesTheRunnerAndReadsAsAnEmptyScope() = runBlocking {
        // D7 MASTERY_READ 无场景分支的端到端证明 + B4/K2a 的空范围形态：大厅轮次申请
        // MASTERY_READ 不再被轮次层 not_authorized 拒发——它到达执行器，因为这次对话没有
        // 科目上下文而返回**本轮无可读范围**（ok=true，不是失败、也不再是 no_subject 错误）。
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "lobby-mastery-read-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway = ScriptedGateway(
                provider,
                listOf(masteryReadLobbyRequest(), finalAnswerOutput()),
            )
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            repository.execute(request()).toList()

            assertEquals(1, repository.toolRunner.executedCallCount)
            val second = gateway.dispatchLog[1].input as TutorLobbyInput
            val outcome = second.toolRoundResults[0].outcomes.single()
            assertEquals(TutorToolName.MASTERY_READ, outcome.tool)
            assertTrue("空范围是 ok=true（不是失败）：$outcome", outcome.ok)
            assertNull("空范围没有错误种类", outcome.errorKind)
            assertTrue(
                "要如实说'本轮无可读范围'：${outcome.summaryMarkdown}",
                outcome.summaryMarkdown.contains("本轮无可读范围"),
            )
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    private fun masteryReadLobbyRequest() = com.tingyun.smartmistakebook.core.model.TutorToolRequestsOutput(
        intentDecision = com.tingyun.smartmistakebook.core.model.TutorIntentDecision(
            intent = com.tingyun.smartmistakebook.core.model.TutorMessageIntent.LEARNING_PROGRESS_LOOKUP,
            confidence = 0.9,
            explicitActionRequest = true,
            memoryPreference = com.tingyun.smartmistakebook.core.model.TutorMemoryPreference.UNCHANGED,
            requestedLocalCapability =
                com.tingyun.smartmistakebook.core.model.TutorRequestedLocalCapability.NONE,
        ),
        calls = listOf(
            TutorToolCall(
                tool = TutorToolName.MASTERY_READ,
                rationale = "学生想了解掌握情况",
                terms = emptyList(),
            ),
        ),
        modelVersion = "tool-loop-model-v1",
    )

    @Test
    fun toolLoopBeyondRoundBudgetFailsFastWithoutSuccess() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = "tool-loop-violation-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
        val database = StudyDatabaseFactory.open(context, databaseName)
        try {
            val gateway = ScriptedGateway(provider, listOf(toolRequestOutput(), toolRequestOutput(), toolRequestOutput()))
            val repository = com.tingyun.smartmistakebook.core.data.model.RoomModelTaskRepository(
                database = database,
                gateway = gateway,
                clock = { 2_000L },
                knowledgeBaseAvailability = readyKnowledgeBaseAvailability(),
            )
            val snapshots = repository.execute(request()).toList()

            val final = snapshots.last()
            // 协议违规的合法结局：任务进入拒绝态（永久或可重试均可），
            // 但绝不允许违规输出变成 SUCCEEDED。
            assertTrue(
                "协议违规任务不应成功：${final.status}",
                final.status == ModelTaskStatus.RETRYABLE_FAILURE ||
                    final.status == ModelTaskStatus.PERMANENT_FAILURE,
            )
            assertTrue(final.output !is TutorLobbyOutput)
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
