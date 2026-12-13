package com.tingyun.smartmistakebook.feature.capture

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tingyun.smartmistakebook.core.domain.BackupWriteDeferredException
import com.tingyun.smartmistakebook.core.domain.CaptureDraftImportRequest
import com.tingyun.smartmistakebook.core.domain.CaptureDraftSummary
import com.tingyun.smartmistakebook.core.domain.CaptureDraftWorkspaceIdentity
import com.tingyun.smartmistakebook.core.domain.CaptureEntryOrigin
import com.tingyun.smartmistakebook.core.domain.CaptureFailureCode
import com.tingyun.smartmistakebook.core.domain.CaptureInputSource
import com.tingyun.smartmistakebook.core.domain.CaptureSourceAssetUnreadableException
import com.tingyun.smartmistakebook.core.domain.CaptureWorkflowAction
import com.tingyun.smartmistakebook.core.domain.CaptureWorkflowPhase
import com.tingyun.smartmistakebook.core.domain.CaptureWorkflowRepository
import com.tingyun.smartmistakebook.core.domain.CaptureWorkflowState
import com.tingyun.smartmistakebook.core.domain.CaptureWorkflowStateMachine
import com.tingyun.smartmistakebook.core.domain.ConfirmCapturedProblemRequest
import com.tingyun.smartmistakebook.core.domain.ConfirmedTutorSession
import com.tingyun.smartmistakebook.core.domain.ModelTaskRepository
import com.tingyun.smartmistakebook.core.model.ActionType
import com.tingyun.smartmistakebook.core.model.ProviderCapabilitySnapshot
import com.tingyun.smartmistakebook.core.model.AppFailure
import com.tingyun.smartmistakebook.core.model.AppFailureCode
import com.tingyun.smartmistakebook.core.model.Retryability
import com.tingyun.smartmistakebook.core.model.appFailure
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the durable capture workflow: resume, source import, replacement, and commit are all
 * translated into [CaptureWorkflowAction]s so stale results fail closed before they can reach UI.
 */
class CaptureViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val repository: CaptureWorkflowRepository,
    private val modelTasks: ModelTaskRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val resumeDraftId: String? = savedStateHandle
        .get<String>(KEY_RESUME_DRAFT_ID)
        ?.takeIf { it.isNotBlank() }

    private val workflowState = MutableStateFlow(CaptureWorkflowState())
    private val resumeState = MutableStateFlow(
        if (resumeDraftId == null) {
            CaptureResumeLoadState.NOT_REQUESTED
        } else {
            CaptureResumeLoadState.LOADING
        },
    )
    private val providerCapabilities = MutableStateFlow<ProviderCapabilitySnapshot?>(null)
    private val userError = MutableStateFlow<AppFailure?>(null)
    private val pendingTutorSessionId = MutableStateFlow<String?>(null)
    private val importedDraftEvent = MutableStateFlow<CaptureDraftImportedEvent?>(null)
    private val confirmedTutorSession = MutableStateFlow<ConfirmedTutorSession?>(null)
    private var pendingSourceCommand: PendingSourceCommand? = null
    private var pendingConfirmCommand: PendingConfirmCommand? = null
    /** A8：手动建题的创建命令（失败重试要落在同一 requestId 上，不能重复建题）。 */
    private var pendingManualDraftCommand: PendingManualDraftCommand? = null

    val uiState: StateFlow<CaptureWorkflowUiState> = combine(
        workflowState,
        resumeState,
        providerCapabilities,
        userError,
        importedDraftEvent,
    ) { workflow, resume, provider, message, imported ->
        CaptureWorkflowUiState(
            workflow = workflow,
            resumeState = resume,
            providerCapabilities = provider,
            userError = message,
            importedDraft = imported,
        )
    }.combine(pendingTutorSessionId) { state, sessionId ->
        state.copy(pendingTutorSessionId = sessionId)
    }.combine(confirmedTutorSession) { state, confirmed ->
        state.copy(confirmedTutorSession = confirmed)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = CaptureWorkflowUiState(resumeState = resumeState.value),
    )

    init {
        resumeDraftId?.let { draftId ->
            viewModelScope.launch { restore(draftId) }
        }
        refreshProviderCapabilities()
    }

    fun acceptSource(
        uri: String,
        source: CaptureInputSource,
        origin: CaptureEntryOrigin,
        purpose: CaptureAcquisitionPurpose,
        requestId: String = UUID.randomUUID().toString(),
        occurredAtEpochMillis: Long = System.currentTimeMillis(),
        expectedPageCount: Int? = null,
    ) {
        if (uri.isBlank()) return
        if (purpose == CaptureAcquisitionPurpose.NEW_CAPTURE &&
            workflowState.value.phase in BUSY_PHASES
        ) {
            return
        }
        if (purpose != CaptureAcquisitionPurpose.NEW_CAPTURE &&
            workflowState.value.phase !in ALLOW_APPEND_REPLACE_PHASES
        ) {
            return
        }
        if (purpose != CaptureAcquisitionPurpose.NEW_CAPTURE &&
            (workflowState.value.draftId == null ||
                workflowState.value.basisRevisionNumber == null)
        ) {
            return
        }
        pendingConfirmCommand = null
        // 新的照片来源接管后，旧的"手动建题"重试命令不再有效（否则失败重试会重放它）。
        pendingManualDraftCommand = null
        val command = PendingSourceCommand(
            uri = uri,
            source = source,
            origin = origin,
            purpose = purpose,
            requestId = requestId,
            occurredAtEpochMillis = occurredAtEpochMillis,
            expectedDraftId = workflowState.value.draftId.takeUnless { purpose == CaptureAcquisitionPurpose.NEW_CAPTURE },
            expectedRevisionNumber = workflowState.value.basisRevisionNumber
                .takeUnless { purpose == CaptureAcquisitionPurpose.NEW_CAPTURE },
            expectedPageCount = expectedPageCount,
        )
        pendingSourceCommand = command
        userError.value = null
        runPendingSource(command)
    }

    /**
     * A8：手动建题——不拍照、不选图，直接创建一份空源草稿。
     *
     * 只在错题本来源开放：讲题会话要求原题照片（模型要看图），讲题来源的手动草稿
     * 会在确认阶段成为死路，这里不提供假入口。请求沿用
     * [CaptureWorkflowRepository.importDraft]，`localUri = null` 即"没有照片"。
     */
    fun startManualDraft(
        origin: CaptureEntryOrigin,
        requestId: String = UUID.randomUUID().toString(),
        occurredAtEpochMillis: Long = System.currentTimeMillis(),
    ) {
        if (origin != CaptureEntryOrigin.LIBRARY) return
        val current = workflowState.value
        if (current.phase in BUSY_PHASES || current.draftId != null) return
        val command = PendingManualDraftCommand(
            requestId = requestId,
            origin = origin,
            occurredAtEpochMillis = occurredAtEpochMillis,
        )
        pendingManualDraftCommand = command
        pendingSourceCommand = null
        pendingConfirmCommand = null
        userError.value = null
        workflowState.value = CaptureWorkflowStateMachine.reduce(
            current,
            CaptureWorkflowAction.ImportStarted(
                draftId = null,
                basisRevisionNumber = null,
                requestId = requestId,
            ),
        )
        runManualDraft(command)
    }

    fun retryFailedWorkflow() {
        if (workflowState.value.phase != CaptureWorkflowPhase.FAILED) return
        pendingConfirmCommand?.let { pending ->
            confirm(pending.workspaceIdentity, pending.origin)
            return
        }
        pendingManualDraftCommand?.let { command ->
            userError.value = null
            runManualDraft(command)
            return
        }
        val command = pendingSourceCommand ?: return
        userError.value = null
        runPendingSource(command)
    }

    fun confirm(workspaceIdentity: CaptureDraftWorkspaceIdentity, origin: CaptureEntryOrigin) {
        val current = workflowState.value
        val draftId = current.draftId ?: return
        val basisRevisionNumber = current.basisRevisionNumber ?: return
        val requestId = "capture-commit:${UUID.randomUUID()}"
        if (current.phase == CaptureWorkflowPhase.SAVED) return
        pendingConfirmCommand = PendingConfirmCommand(
            workspaceIdentity = workspaceIdentity,
            origin = origin,
        )
        workflowState.value = CaptureWorkflowStateMachine.reduce(
            current,
            CaptureWorkflowAction.CommitStarted(
                draftId = draftId,
                basisRevisionNumber = basisRevisionNumber,
                requestId = requestId,
            ),
        )
        viewModelScope.launch {
            try {
                val request = ConfirmCapturedProblemRequest(
                    draftId = draftId,
                    workspaceIdentity = workspaceIdentity,
                )
                // B5：库录入的回执里带着"这次是不是复用了既有同一题"。它与 savedEntryId 一起
                // 进 SAVED 状态（同一次 reduce 写进去），界面就不会看到"已保存、还不知道是不是复用"。
                var reusedExistingProblem = false
                val savedEntryId = when (origin) {
                    CaptureEntryOrigin.LIBRARY -> repository.confirmAndCommit(request).let { summary ->
                        reusedExistingProblem = summary.reusedExistingProblem
                        summary.errorBookEntryId
                    }
                    CaptureEntryOrigin.TUTOR -> repository.confirmForTutoring(request).let { session ->
                        pendingTutorSessionId.value = session.sessionId
                        confirmedTutorSession.value = session
                        session.errorBookEntryId
                    }
                }
                workflowState.value = CaptureWorkflowStateMachine.reduce(
                    workflowState.value,
                    CaptureWorkflowAction.CommitSucceeded(
                        draftId = draftId,
                        basisRevisionNumber = basisRevisionNumber,
                        requestId = requestId,
                        savedEntryId = savedEntryId,
                        reusedExistingProblem = reusedExistingProblem,
                    ),
                )
                userError.value = null
                pendingConfirmCommand = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // 提交失败的原因过去只进通用文案，logcat 里没有异常类。保留现场用于定位
                // 资产核对 / 工作区 CAS / 唯一约束三类完全不同的失败。runCatching：
                // JVM 单测里的 android.util.Log 是桩，不能让它把状态机留在 COMMITTING。
                runCatching {
                    Log.e("CaptureCommit", "confirm failed for draft $draftId", failure)
                }
                // KD-54：「备份让路」不是保存失败——写根本没有开始，题面/照片都还在本机。
                // 用同一档可重试错误，但把原因说清楚，用户不必猜为什么重试也要等。
                val deferredByBackup = failure is BackupWriteDeferredException
                val sourceUnreadable = failure is CaptureSourceAssetUnreadableException
                workflowState.value = CaptureWorkflowStateMachine.reduce(
                    workflowState.value,
                    CaptureWorkflowAction.Failed(
                        draftId = draftId,
                        basisRevisionNumber = basisRevisionNumber,
                        requestId = requestId,
                        code = CaptureFailureCode.COMMIT_REJECTED,
                        canRetry = true,
                    ),
                )
                userError.value = appFailure(
                    code = AppFailureCode.DATABASE_WRITE_FAILED,
                    title = when {
                        deferredByBackup -> "备份正在进行，这次保存没有开始"
                        sourceUnreadable -> "题图文件已损坏"
                        else -> "这次保存没有完成"
                    },
                    message = when {
                        deferredByBackup ->
                            "题目和照片都还在本机；等备份完成后重试即可，不会重复建题。"
                        sourceUnreadable ->
                            "这张题图的文件已经无法读取，重试也不会恢复。题目文字还在本机，请重新拍/选这张图后再保存。"
                        else -> when (origin) {
                            CaptureEntryOrigin.LIBRARY ->
                                "题目可能还没有保存完成。请直接重试，系统不会重复建题。"
                            CaptureEntryOrigin.TUTOR ->
                                "题目已经留在本机，但讲题会话可能还没有打开。请直接重试；不会自动存入错题本。"
                        }
                    },
                    dataPreserved = true,
                    retryability = Retryability.RETRYABLE,
                    primaryAction = ActionType.RETRY,
                )
            }
        }
    }

    fun refreshProviderCapabilities() {
        viewModelScope.launch {
            providerCapabilities.value = runCatching {
                withContext(ioDispatcher) { modelTasks.capabilities() }
            }.getOrNull()
        }
    }

    fun onTutorSessionConsumed(sessionId: String) {
        if (pendingTutorSessionId.value == sessionId) {
            pendingTutorSessionId.value = null
        }
        if (confirmedTutorSession.value?.sessionId == sessionId) {
            confirmedTutorSession.value = null
        }
    }

    fun consumeDraftImported(requestId: String) {
        if (importedDraftEvent.value?.requestId == requestId) {
            importedDraftEvent.value = null
        }
    }

    fun reset() {
        pendingSourceCommand = null
        pendingConfirmCommand = null
        pendingManualDraftCommand = null
        pendingTutorSessionId.value = null
        importedDraftEvent.value = null
        confirmedTutorSession.value = null
        userError.value = null
        resumeState.value = CaptureResumeLoadState.NOT_REQUESTED
        workflowState.value = CaptureWorkflowStateMachine.reduce(
            workflowState.value,
            CaptureWorkflowAction.Reset(),
        )
    }

    private fun runPendingSource(command: PendingSourceCommand) {
        workflowState.value = CaptureWorkflowStateMachine.reduce(
            workflowState.value,
            CaptureWorkflowAction.ImportStarted(
                draftId = command.expectedDraftId,
                basisRevisionNumber = command.expectedRevisionNumber,
                requestId = command.requestId,
            ),
        )
        viewModelScope.launch {
            try {
                val summary = withContext(ioDispatcher) {
                    when (command.purpose) {
                        CaptureAcquisitionPurpose.NEW_CAPTURE -> repository.importDraft(
                            CaptureDraftImportRequest(
                                requestId = command.requestId,
                                localUri = command.uri,
                                source = command.source,
                                origin = command.origin,
                                occurredAtEpochMillis = command.occurredAtEpochMillis,
                            ),
                        )
                        CaptureAcquisitionPurpose.REPLACE_DRAFT,
                        CaptureAcquisitionPurpose.APPEND_DRAFT,
                        -> {
                            val current = workflowState.value
                            if (current.phase != CaptureWorkflowPhase.IMPORTING) {
                                throw IllegalStateException("Capture workflow left importing")
                            }
                            when (command.purpose) {
                                CaptureAcquisitionPurpose.REPLACE_DRAFT -> repository.replaceDraft(
                                    com.tingyun.smartmistakebook.core.domain.ReplaceCaptureDraftRequest(
                                        requestId = command.requestId,
                                        replacedDraftId = requireNotNull(command.expectedDraftId),
                                        expectedReplacedRevisionNumber =
                                            requireNotNull(command.expectedRevisionNumber),
                                        localUri = command.uri,
                                        source = command.source,
                                        occurredAtEpochMillis = command.occurredAtEpochMillis,
                                    ),
                                )
                                CaptureAcquisitionPurpose.APPEND_DRAFT -> repository.appendDraftPage(
                                    com.tingyun.smartmistakebook.core.domain.AppendCaptureDraftPageRequest(
                                        requestId = command.requestId,
                                        draftId = requireNotNull(command.expectedDraftId),
                                        expectedRevisionNumber =
                                            requireNotNull(command.expectedRevisionNumber),
                                        expectedPageCount = requireNotNull(command.expectedPageCount),
                                        localUri = command.uri,
                                        source = command.source,
                                        occurredAtEpochMillis = command.occurredAtEpochMillis,
                                    ),
                                )
                            }
                        }
                    }
                }
                applyDraftSummary(
                    summary = summary,
                    requestId = command.requestId,
                    occurredAtEpochMillis = command.occurredAtEpochMillis,
                    sourceUri = command.uri,
                    purpose = command.purpose,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                workflowState.value = CaptureWorkflowStateMachine.reduce(
                    workflowState.value,
                    CaptureWorkflowAction.Failed(
                        draftId = command.expectedDraftId,
                        basisRevisionNumber = command.expectedRevisionNumber,
                        requestId = command.requestId,
                        code = CaptureFailureCode.IMPORT_REJECTED,
                        canRetry = true,
                    ),
                )
                userError.value = appFailure(
                    code = AppFailureCode.ASSET_UNREADABLE,
                    title = "题图没有安全保存",
                    message = when (command.purpose) {
                        CaptureAcquisitionPurpose.NEW_CAPTURE,
                        CaptureAcquisitionPurpose.REPLACE_DRAFT,
                        -> "这张图片暂时无法安全保存，原题仍然保留，请重试。"
                        CaptureAcquisitionPurpose.APPEND_DRAFT ->
                            "补拍的页面没有保存成功，原来的页面仍然安全保留，请重试。"
                    },
                    dataPreserved = true,
                    retryability = Retryability.RETRYABLE,
                    primaryAction = ActionType.RETRY,
                )
            }
        }
    }

    private fun runManualDraft(command: PendingManualDraftCommand) {
        viewModelScope.launch {
            try {
                val summary = withContext(ioDispatcher) {
                    repository.importDraft(
                        CaptureDraftImportRequest(
                            requestId = command.requestId,
                            origin = command.origin,
                            occurredAtEpochMillis = command.occurredAtEpochMillis,
                        ),
                    )
                }
                applyDraftSummary(
                    summary = summary,
                    requestId = command.requestId,
                    occurredAtEpochMillis = command.occurredAtEpochMillis,
                    sourceUri = null,
                    purpose = CaptureAcquisitionPurpose.NEW_CAPTURE,
                )
                pendingManualDraftCommand = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // KD-54：备份让路不是创建失败——写没有开始；用可重试错误并说清原因。
                val deferredByBackup = failure is BackupWriteDeferredException
                workflowState.value = CaptureWorkflowStateMachine.reduce(
                    workflowState.value,
                    CaptureWorkflowAction.Failed(
                        draftId = null,
                        basisRevisionNumber = null,
                        requestId = command.requestId,
                        code = CaptureFailureCode.IMPORT_REJECTED,
                        canRetry = true,
                    ),
                )
                userError.value = appFailure(
                    code = AppFailureCode.DATABASE_WRITE_FAILED,
                    title = if (deferredByBackup) {
                        "备份正在进行，这次手动建题没有开始"
                    } else {
                        "手动建题没有创建成功"
                    },
                    message = if (deferredByBackup) {
                        "题面还没有保存；等备份完成后重试即可，不会重复建题。"
                    } else {
                        "这道题还没有保存。请直接重试，系统不会重复建题。"
                    },
                    dataPreserved = true,
                    retryability = Retryability.RETRYABLE,
                    primaryAction = ActionType.RETRY,
                )
            }
        }
    }

    private fun applyDraftSummary(
        summary: CaptureDraftSummary,
        requestId: String,
        occurredAtEpochMillis: Long,
        sourceUri: String?,
        purpose: CaptureAcquisitionPurpose,
    ) {
        workflowState.value = CaptureWorkflowStateMachine.reduce(
            workflowState.value,
            CaptureWorkflowAction.DraftImported(
                draftId = summary.draftId,
                basisRevisionNumber = summary.revisionNumber,
                requestId = requestId,
            ),
        )
        pendingSourceCommand = null
        importedDraftEvent.value = CaptureDraftImportedEvent(
            requestId = requestId,
            occurredAtEpochMillis = occurredAtEpochMillis,
            sourceUri = sourceUri,
            purpose = purpose,
            summary = summary,
        )
        userError.value = null
    }

    private suspend fun restore(draftId: String) {
        resumeState.value = CaptureResumeLoadState.LOADING
        val resumable = try {
            withContext(ioDispatcher) { repository.readPendingCapture(draftId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (resumable == null) {
            resumeState.value = CaptureResumeLoadState.MISSING
            workflowState.value = CaptureWorkflowStateMachine.reduce(
                CaptureWorkflowState(),
                CaptureWorkflowAction.Failed(
                    draftId = draftId,
                    basisRevisionNumber = null,
                    requestId = null,
                    code = CaptureFailureCode.IMPORT_REJECTED,
                    canRetry = false,
                ),
            )
            return
        }
        resumable.tutorSessionId?.let { sessionId ->
            resumeState.value = CaptureResumeLoadState.REDIRECTING
            pendingTutorSessionId.value = sessionId
            workflowState.value = CaptureWorkflowState(
                phase = CaptureWorkflowPhase.REVIEWING,
                draftId = resumable.draftId,
                basisRevisionNumber = resumable.currentRevisionNumber,
            )
            return
        }
        workflowState.value = CaptureWorkflowState(
            phase = if (resumable.latestParseTask?.status ==
                com.tingyun.smartmistakebook.core.model.ModelTaskStatus.SUCCEEDED
            ) {
                CaptureWorkflowPhase.REVIEWING
            } else {
                CaptureWorkflowPhase.ASSESSING
            },
            draftId = resumable.draftId,
            basisRevisionNumber = resumable.currentRevisionNumber,
        )
        resumeState.value = CaptureResumeLoadState.READY
    }

    private data class PendingSourceCommand(
        val uri: String,
        val source: CaptureInputSource,
        val origin: CaptureEntryOrigin,
        val purpose: CaptureAcquisitionPurpose,
        val requestId: String,
        val occurredAtEpochMillis: Long,
        val expectedDraftId: String?,
        val expectedRevisionNumber: Int?,
        val expectedPageCount: Int?,
    )

    private data class PendingConfirmCommand(
        val workspaceIdentity: CaptureDraftWorkspaceIdentity,
        val origin: CaptureEntryOrigin,
    )

    /** A8：手动建题的创建命令（无来源文件、无来源类型）。 */
    private data class PendingManualDraftCommand(
        val requestId: String,
        val origin: CaptureEntryOrigin,
        val occurredAtEpochMillis: Long,
    )

    private companion object {
        const val KEY_RESUME_DRAFT_ID = "resumeDraftId"
        val BUSY_PHASES = setOf(
            CaptureWorkflowPhase.IMPORTING,
            CaptureWorkflowPhase.ASSESSING,
            CaptureWorkflowPhase.PARSING,
            CaptureWorkflowPhase.COMMITTING,
        )
        val ALLOW_APPEND_REPLACE_PHASES = setOf(
            CaptureWorkflowPhase.ASSESSING,
            CaptureWorkflowPhase.PARSING,
            CaptureWorkflowPhase.REVIEWING,
            CaptureWorkflowPhase.FAILED,
        )
    }
}
