package com.tingyun.smartmistakebook.core.data.capture

import android.content.Context
import android.net.Uri
import android.util.Log
import com.tingyun.smartmistakebook.core.database.AppendProblemDraftSourceAssetCommand
import com.tingyun.smartmistakebook.core.database.CommitProblemDraftCommand
import com.tingyun.smartmistakebook.core.database.CommitTutorSessionCommand
import com.tingyun.smartmistakebook.core.database.ConfirmAndCommitProblemDraftFromWorkspaceCommand
import com.tingyun.smartmistakebook.core.database.CanonicalSourceAssetRecord
import com.tingyun.smartmistakebook.core.database.ConsumeProblemDraftEditWorkspaceCommand
import com.tingyun.smartmistakebook.core.database.CreateSplitImportJobCommand
import com.tingyun.smartmistakebook.core.database.ConfirmTutorSessionFromWorkspaceCommand
import com.tingyun.smartmistakebook.core.database.CreateProblemDraftCommand
import com.tingyun.smartmistakebook.core.database.EndTutorSessionCommand
import com.tingyun.smartmistakebook.core.database.ImmutablePayloadConflictException
import com.tingyun.smartmistakebook.core.database.ProblemDraftRevisionRecord
import com.tingyun.smartmistakebook.core.database.ProblemDraftSourceAssetRecord
import com.tingyun.smartmistakebook.core.database.ProblemDraftRecord
import com.tingyun.smartmistakebook.core.database.ProblemDraftEditWorkspaceRecord
import com.tingyun.smartmistakebook.core.database.ProblemDraftWriteResult
import com.tingyun.smartmistakebook.core.database.PendingCaptureDraftRecord
import com.tingyun.smartmistakebook.core.database.ReviseProblemDraftCommand
import com.tingyun.smartmistakebook.core.database.ReplaceProblemDraftCommand
import com.tingyun.smartmistakebook.core.database.SaveProblemDraftEditWorkspaceCommand
import com.tingyun.smartmistakebook.core.database.SplitImportQuestionSeed
import com.tingyun.smartmistakebook.core.database.SplitProblemDraftCommand
import com.tingyun.smartmistakebook.core.database.StudyDatabasePort
import com.tingyun.smartmistakebook.core.database.StudyDbValue
import com.tingyun.smartmistakebook.core.database.TutorSessionRecord
import com.tingyun.smartmistakebook.core.data.model.OpenAiImageGenerationChannel
import com.tingyun.smartmistakebook.core.data.model.sha256Hex
import com.tingyun.smartmistakebook.core.data.splitimport.RoomSplitImportRepository
import com.tingyun.smartmistakebook.core.domain.CaptureSourceAssetUnreadableException
import com.tingyun.smartmistakebook.core.domain.CaptureDraftImportRequest
import com.tingyun.smartmistakebook.core.domain.AppendCaptureDraftPageRequest
import com.tingyun.smartmistakebook.core.domain.BackupWriteGate
import com.tingyun.smartmistakebook.core.domain.CaptureDraftWorkspaceSnapshot
import com.tingyun.smartmistakebook.core.domain.SplitRegionDraftsRequest
import com.tingyun.smartmistakebook.core.domain.CaptureDraftSummary
import com.tingyun.smartmistakebook.core.domain.CaptureDraftSplitResult
import com.tingyun.smartmistakebook.core.domain.CaptureEntryOrigin
import com.tingyun.smartmistakebook.core.domain.CaptureInputSource
import com.tingyun.smartmistakebook.core.domain.CaptureSourcePage
import com.tingyun.smartmistakebook.core.domain.CaptureWorkflowRepository
import com.tingyun.smartmistakebook.core.domain.CleanImageGenerator
import com.tingyun.smartmistakebook.core.domain.FigureArtifactRef
import com.tingyun.smartmistakebook.core.domain.CleanImageRequest
import com.tingyun.smartmistakebook.core.domain.CapturedProblemCommitSummary
import com.tingyun.smartmistakebook.core.domain.ModelTaskRepository
import java.io.File
import com.tingyun.smartmistakebook.core.domain.ConfirmCapturedProblemRequest
import com.tingyun.smartmistakebook.core.domain.ConfirmedTutorSession
import com.tingyun.smartmistakebook.core.domain.ConsumeCaptureDraftWorkspaceRequest
import com.tingyun.smartmistakebook.core.domain.EndTutorSessionWithoutSaveRequest
import com.tingyun.smartmistakebook.core.domain.EndTutorSessionWithoutSaveResult
import com.tingyun.smartmistakebook.core.domain.PendingCaptureItem
import com.tingyun.smartmistakebook.core.domain.PendingCaptureStage
import com.tingyun.smartmistakebook.core.domain.ResumableCaptureDraft
import com.tingyun.smartmistakebook.core.domain.ReplaceCaptureDraftRequest
import com.tingyun.smartmistakebook.core.domain.SaveTutorSessionRequest
import com.tingyun.smartmistakebook.core.domain.SaveCaptureDraftWorkspaceRequest
import com.tingyun.smartmistakebook.core.domain.SplitCaptureDraftRequest
import com.tingyun.smartmistakebook.core.model.CapturedFigureReference
import com.tingyun.smartmistakebook.core.model.CapturedQuestionDocument
import com.tingyun.smartmistakebook.core.model.CapturedQuestionDocumentFingerprint
import com.tingyun.smartmistakebook.core.model.CaptureDraftWorkspaceCodec
import com.tingyun.smartmistakebook.core.model.CaptureDraftWorkspaceFingerprint
import com.tingyun.smartmistakebook.core.model.ContentBlock
import com.tingyun.smartmistakebook.core.model.FigureGenerationDecision
import com.tingyun.smartmistakebook.core.model.FigureGenerationMethod
import com.tingyun.smartmistakebook.core.model.ImagePipelineClassifyInput
import com.tingyun.smartmistakebook.core.model.ImagePipelineClassifyOutput
import com.tingyun.smartmistakebook.core.model.ImagePipelineProblemKind
import com.tingyun.smartmistakebook.core.model.ModelTaskRequest
import com.tingyun.smartmistakebook.core.model.ModelTaskSnapshot
import com.tingyun.smartmistakebook.core.model.ModelTaskStatus
import com.tingyun.smartmistakebook.core.model.NormalizedSourceRegion
import com.tingyun.smartmistakebook.core.model.QuestionBlockEvidence
import com.tingyun.smartmistakebook.core.model.QuestionBlockProvenance
import com.tingyun.smartmistakebook.core.model.QuestionBlockReviewStatus
import com.tingyun.smartmistakebook.core.model.QuestionDocument
import com.tingyun.smartmistakebook.core.model.QuestionDocumentMarkdownProjection
import com.tingyun.smartmistakebook.core.model.WritingLayer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.map

class RoomCaptureWorkflowRepository internal constructor(
    private val database: StudyDatabasePort,
    private val assetVault: AndroidCanonicalAssetVault,
    private val localTextRecognizer: LocalQuestionTextRecognizer,
    private val cleanRedraw: CleanImageGenerator? = null,
    private val cleanRedrawScope: CoroutineScope? = null,
    private val modelTasks: ModelTaskRepository? = null,
    /**
     * Whether this build may send model rounds at all (flavour capability). A save path
     * only runs the model-decided redraw round when this returns true.
     */
    private val captureEgressAllowed: () -> Boolean = { false },
    /** Split-review ledger; null in tests that never split. */
    private val splitImports: RoomSplitImportRepository? = null,
    /**
     * KD-54「让路」门：备份快照期间，采集侧的数据库写入口在门前短暂排队（超时给可重试
     * 提示），而不是把写请求送进被 `VACUUM INTO` 占住的连接池。默认进程内共享实例，
     * 与备份仓库同一道门；测试可注入自己的门。
     */
    private val writeGate: BackupWriteGate = BackupWriteGate.shared,
) : CaptureWorkflowRepository {
    /**
     * AUD-09 净化作业执行器：把"分类 → 重绘 → 挂接"升级成有持久身份、可续跑、不重复付费的作业。
     * 装配就是它的依赖缝——出网门与调用点同一实值（[captureEgressAllowed]），分类轮走模型台账
     * （[modelTasks]，终态即重放），生成轮走 [cleanRedraw]（凭证门在实现里），挂接走 [database]。
     */
    private val cleanRedrawTasks = CleanRedrawTaskRunner(
        tasks = database,
        egressAllowed = captureEgressAllowed,
        readSourceAsset = { assetId -> database.readCanonicalSourceAsset(assetId) },
        // 读取时再核对一次（AUD-09：出网前逐位校验）：从"决定重绘"到真正出网之间文件仍可能
        // 被替换；核对不过即放弃重绘，题面保留原图，失败落 SOURCE_UNREADABLE。
        readSourceBytes = { record ->
            runCatching { assetVault.resolve(record).readBytes() }.getOrNull()
        },
        // WG-02（4E）：分类轮先看转写期同型 proposal——已有有效判定就不重复调
        // IMAGE_PIPELINE_CLASSIFY（从转写到提交只判一次）；缺省/失效才出网判定。
        classify = { request ->
            resolveCleanRedrawClassifyKind(
                request = request,
                readCommittedDocument = { draftId ->
                    database.readProblemDraft(draftId)?.currentRevision?.questionDocument
                },
                needsJudgment = { classifyProblemKind(request) },
            )
        },
        generateClean = { record, bytes, parent ->
            cleanRedraw?.generateClean(
                CleanImageRequest(
                    originalBytes = bytes,
                    mimeType = record.mimeType,
                    parent = parent,
                    // 逻辑操作身份绑定持久作业（不含 method）；重试仍是同一操作。
                    operationId = "clean-redraw-op:${parent.taskId}",
                ),
            )
        },
        attach = { revisionId, artifact ->
            attachCleanRedrawArtifact(
                problemRevisionId = revisionId,
                artifact = artifact,
            )
        },
        // 4E WG-08 T1b：保存期净化也必须在产物落盘后回填
        // `figure_generation_attempt.output_asset_id`（审计链不区分"保存期/显式"两条入口）。
        // 资产 id 与挂接实现的落盘幂等键同一口径（`clean-` + 输出字节 sha——类型化引用里的
        // contentSha256 就是同一口径的 sha）。回填是 best-effort（runner 包住异常）：失败只丢
        // 一条审计链接，不改判已成功的挂接。
        onAttached = { artifact ->
            when (artifact) {
                is FigureArtifactRef.CanonicalImage -> artifact.attemptId?.let { attemptId ->
                    database.attachFigureGenerationAttemptOutput(
                        attemptId = attemptId,
                        outputAssetId = "clean-" + artifact.contentSha256,
                    )
                }

                // JS 快照（4E.2 前生产不产生）：没有 canonical 资产可回填，如实不写。
                is FigureArtifactRef.JsSnapshot -> Unit
            }
        },
    )

    /**
     * KD-54：把一次数据库写放进备份让路门。**只包数据库写**，不包模型轮 / OCR / 重绘—
     * 那些可能跑分钟级；包进来会让备份等待在途写排空时被它们拖住并超时。备份快照期间
     * 到达的写会在门前短暂排队，超时抛可重试的
     * [com.tingyun.smartmistakebook.core.domain.BackupWriteDeferredException]。
     */
    private suspend fun <T> admittedWrite(entry: String, block: suspend () -> T): T =
        writeGate.withWriteAdmission(entry, block)

    override fun observePendingCaptures(): Flow<List<PendingCaptureItem>> =
        database.observePendingCaptureDrafts().map { records ->
            records.map { record -> record.toPendingCaptureItem() }
        }.flowOn(Dispatchers.IO)

    override suspend fun readPendingCapture(draftId: String): ResumableCaptureDraft? =
        withContext(Dispatchers.IO) {
            require(draftId.isNotBlank()) { "Pending capture draft id must not be blank" }
            database.readPendingCaptureDraft(draftId)?.toResumableCaptureDraft()
        }

    override suspend fun abandonPendingCapture(
        draftId: String,
        expectedRevisionNumber: Int,
        abandonedAtEpochMillis: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        require(draftId.isNotBlank()) { "Pending capture draft id must not be blank" }
        require(expectedRevisionNumber > 0) { "Pending capture revision must be positive" }
        require(abandonedAtEpochMillis > 0) {
            "Pending capture abandonment time must be positive"
        }
        admittedWrite("放弃待处理草稿") {
            database.abandonPendingProblemDraft(
                draftId = draftId,
                expectedRevisionNumber = expectedRevisionNumber,
                abandonedAtEpochMillis = abandonedAtEpochMillis,
            )
        }
    }

    override suspend fun readDraftWorkspace(
        draftId: String,
    ): CaptureDraftWorkspaceSnapshot? = withContext(Dispatchers.IO) {
        require(draftId.isNotBlank()) { "Capture workspace draft id must not be blank" }
        database.readProblemDraftEditWorkspace(draftId)?.toDomainWorkspaceSnapshot()
    }

    override suspend fun saveDraftWorkspace(
        request: SaveCaptureDraftWorkspaceRequest,
    ): CaptureDraftWorkspaceSnapshot = withContext(Dispatchers.IO) {
        val encoded = CaptureDraftWorkspaceCodec.encode(request.workspace)
        val result = admittedWrite("保存草稿工作区") {
            database.saveProblemDraftEditWorkspace(
                SaveProblemDraftEditWorkspaceCommand(
                    draftId = request.draftId,
                    basisRevisionNumber = request.basisRevisionNumber,
                    expectedWorkspaceVersion = request.expectedWorkspaceVersion,
                    expectedWorkspaceFingerprint = request.expectedWorkspaceFingerprint,
                    snapshotSchemaVersion = request.workspace.schemaVersion,
                    workspaceSnapshot = encoded,
                    workspaceFingerprint = CaptureDraftWorkspaceFingerprint.ofEncoded(encoded),
                    updatedAtEpochMillis = request.occurredAtEpochMillis,
                ),
            )
        }
        result.workspace.toDomainWorkspaceSnapshot()
    }

    override suspend fun consumeDraftWorkspace(
        request: ConsumeCaptureDraftWorkspaceRequest,
    ): Boolean = withContext(Dispatchers.IO) {
        admittedWrite("消费草稿工作区") {
            database.consumeProblemDraftEditWorkspace(
                ConsumeProblemDraftEditWorkspaceCommand(
                    draftId = request.identity.draftId,
                    basisRevisionNumber = request.identity.basisRevisionNumber,
                    expectedWorkspaceVersion = request.identity.workspaceVersion,
                    expectedWorkspaceFingerprint = request.identity.workspaceFingerprint,
                ),
            )
        }
    }

    override suspend fun importDraft(request: CaptureDraftImportRequest): CaptureDraftSummary =
        withContext(Dispatchers.IO) {
            val draftId = stableId("draft", request.requestId)
            // A8：`localUri == null` 是**手动建题**——没有照片可导入，直接建一份空源草稿。
            // 手动草稿的完成态是错题本入库；讲题会话要求原题照片（模型要看图），这里
            // 明确拒绝 TUTOR 来源，不给一个走到确认才死掉的入口。
            val localUri = request.localUri
            require(localUri != null || request.origin == CaptureEntryOrigin.LIBRARY) {
                "Manual transcription is only available for library captures"
            }
            val imported = localUri?.let { uri ->
                assetVault.import(
                    localUri = uri,
                    sourceType = requireNotNull(request.source).toDbValue(),
                    createdAtEpochMillis = request.occurredAtEpochMillis,
                )
            }
            fun validateReplay(draft: ProblemDraftRecord) {
                if (imported == null) {
                    validateManualImportReplay(draft, request)
                } else {
                    validateImportReplay(draft, request, checkNotNull(imported))
                }
            }
            val existing = database.readProblemDraft(draftId)
            val draft = if (existing != null) {
                validateReplay(existing)
                existing
            } else {
                val created = createInitialDraft(draftId, request, imported)
                if (!created.created) validateReplay(created.draft)
                created.draft
            }
            if (draft.currentRevision.author != StudyDbValue.ProblemDraftAuthor.CAPTURE_IMPORT) {
                return@withContext draft.toSummary()
            }
            recognizePendingDraft(draft)
        }

    override suspend fun appendDraftPage(
        request: AppendCaptureDraftPageRequest,
    ): CaptureDraftSummary = withContext(Dispatchers.IO) {
        val imported = assetVault.import(
            localUri = request.localUri,
            sourceType = request.source.toDbValue(),
            createdAtEpochMillis = request.occurredAtEpochMillis,
        )
        admittedWrite("追加拍摄页") {
            database.appendProblemDraftSourceAsset(
                AppendProblemDraftSourceAssetCommand(
                    draftId = request.draftId,
                    expectedRevisionNumber = request.expectedRevisionNumber,
                    expectedSourceAssetCount = request.expectedPageCount,
                    sourceAsset = imported,
                    appendedAtEpochMillis = request.occurredAtEpochMillis,
                ),
            )
        }.draft.toSummary()
    }

    override suspend fun replaceDraft(
        request: ReplaceCaptureDraftRequest,
    ): CaptureDraftSummary = withContext(Dispatchers.IO) {
        val replacementDraftId = stableId(
            "replacement-draft",
            "${request.replacedDraftId}:${request.requestId}",
        )
        val replaced = database.readProblemDraft(request.replacedDraftId)
            ?: error("Capture draft no longer exists")
        database.readProblemDraft(replacementDraftId)?.let { completed ->
            validateCompletedReplacement(replaced, completed, request)
            val replayedAsset = try {
                assetVault.import(
                    localUri = request.localUri,
                    sourceType = request.source.toDbValue(),
                    createdAtEpochMillis = request.occurredAtEpochMillis,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            replayedAsset?.let {
                if (completed.sourceAsset?.hasSameCanonicalContent(replayedAsset) != true) {
                    throw ImmutablePayloadConflictException(
                        "capture_replacement_request",
                        request.requestId,
                    )
                }
            }
            return@withContext recognizeReplacementBestEffort(completed)
        }
        val imported = assetVault.import(
            localUri = request.localUri,
            sourceType = request.source.toDbValue(),
            createdAtEpochMillis = request.occurredAtEpochMillis,
        )
        val replacementCommand = initialDraftCommand(
            draftId = replacementDraftId,
            sourceAsset = imported,
            origin = replaced.origin,
            occurredAtEpochMillis = request.occurredAtEpochMillis,
            requestFingerprint = replacementRequestFingerprint(replaced, request),
        )
        val replacement = admittedWrite("替换草稿") {
            database.replaceProblemDraft(
                ReplaceProblemDraftCommand(
                    replacedDraftId = request.replacedDraftId,
                    expectedReplacedRevisionNumber = request.expectedReplacedRevisionNumber,
                    replacement = replacementCommand,
                    replacedAtEpochMillis = request.occurredAtEpochMillis,
                ),
            )
        }.replacement
        recognizeReplacementBestEffort(replacement)
    }

    override suspend fun splitDraft(
        request: SplitCaptureDraftRequest,
    ): CaptureDraftSplitResult = withContext(Dispatchers.IO) {
        val replaced = database.readProblemDraft(request.draftId)
            ?: error("Capture draft no longer exists")
        require(replaced.currentRevision.revisionNumber == request.expectedRevisionNumber) {
            "Capture draft changed before it could be split"
        }
        require(
            replaced.sourceAssets.size == 1 &&
                replaced.sourceAsset?.sourceAssetId == request.sourceAssetId,
        ) {
            "Only one-page captures can be split automatically"
        }
        val splitDraftIds = request.regions.mapIndexed { index, region ->
            splitDraftId(request, index, region)
        }
        val completed = splitDraftIds.map { splitDraftId ->
            database.readProblemDraft(splitDraftId)
        }
        if (completed.all { it != null }) {
            require(
                replaced.status == StudyDbValue.ProblemDraftStatus.ABANDONED &&
                    replaced.updatedAtEpochMillis == request.occurredAtEpochMillis,
            ) { "Capture split replay does not match the completed operation" }
            val splitDrafts = completed.filterNotNull().map { it.toSummary() }
            return@withContext CaptureDraftSplitResult(
                created = false,
                replacedDraftId = replaced.draftId,
                splitDrafts = splitDrafts,
                splitJobId = registerSplitJob(request, replaced, splitDrafts),
            )
        }
        require(completed.all { it == null }) { "Capture split is only partially present" }

        // 切分只对照片草稿成立；空源草稿没有可裁的页 0 源图（上面的 require 已挡住，
        // 这里把"没有照片"和"照片有几页"分开表达，避免把空源读成一张假图）。
        val splitSource = checkNotNull(replaced.sourceAsset) {
            "A manual draft has no source page to split"
        }
        val croppedAssets = mutableListOf<CanonicalSourceAssetRecord>()
        try {
            request.regions.forEach { region ->
                croppedAssets += assetVault.crop(
                    source = splitSource,
                    region = region,
                    createdAtEpochMillis = request.occurredAtEpochMillis,
                )
            }
            val replacements = croppedAssets.mapIndexed { index, asset ->
                initialDraftCommand(
                    draftId = splitDraftIds[index],
                    sourceAsset = asset,
                    origin = replaced.origin,
                    occurredAtEpochMillis = request.occurredAtEpochMillis,
                    requestFingerprint = splitRequestFingerprint(
                        replaced = replaced,
                        request = request,
                        region = request.regions[index],
                        regionIndex = index,
                        cropped = asset,
                    ),
                )
            }
            val result = admittedWrite("切分草稿") {
                database.splitProblemDraft(
                    SplitProblemDraftCommand(
                        replacedDraftId = replaced.draftId,
                        expectedReplacedRevisionNumber = request.expectedRevisionNumber,
                        replacements = replacements,
                        splitAtEpochMillis = request.occurredAtEpochMillis,
                    ),
                )
            }
            val splitDrafts = result.replacements.map { it.toSummary() }
            CaptureDraftSplitResult(
                created = result.created,
                replacedDraftId = replaced.draftId,
                splitDrafts = splitDrafts,
                splitJobId = registerSplitJob(request, replaced, splitDrafts),
            )
        } catch (failure: Exception) {
            croppedAssets.forEach { asset ->
                if (database.readCanonicalSourceAsset(asset.sourceAssetId) == null) {
                    runCatching { assetVault.delete(asset) }
                }
            }
            throw failure
        }
    }

    /**
     * Register the split-review job the review page reads. Runs after the draft
     * split so each question row can carry its pre-created draft id; replay-safe
     * because the deterministic fingerprint and job id reuse the stored job.
     */
    private suspend fun registerSplitJob(
        request: SplitCaptureDraftRequest,
        replaced: ProblemDraftRecord,
        splitDrafts: List<CaptureDraftSummary>,
    ): String? {
        val splitImports = splitImports ?: return null
        val jobId = "capture-split:" + request.requestId
        val command = CreateSplitImportJobCommand(
            jobId = jobId,
            sourceKind = StudyDbValue.SplitImportSourceKind.SINGLE_PAGE,
            sourceFingerprint = requestFingerprint(
                "capture-split-job-v1",
                request.requestId,
                request.draftId,
                request.assessmentRequestId,
                request.occurredAtEpochMillis.toString(),
            ),
            sourceUri = Uri.fromFile(
                assetVault.resolve(
                    checkNotNull(replaced.sourceAsset) {
                        "A manual draft has no source page to register for split review"
                    },
                ),
            ).toString(),
            pageCount = 1,
            createdAtEpochMillis = request.occurredAtEpochMillis,
        )
        val questions = request.regions.mapIndexed { index, region ->
            SplitImportQuestionSeed(
                left = region.left,
                top = region.top,
                right = region.right,
                bottom = region.bottom,
                pageIndex = 0,
                prioritised = true,
                splitDraftId = splitDrafts.getOrNull(index)?.draftId,
            )
        }
        admittedWrite("登记切分作业") {
            splitImports.createSplitJob(command, questions)
            // A false result means the job was already past PREPARING (a replay
            // promoted it, or the student discarded it first), so it is not worth
            // escalating. The case that does matter — a crash between these two
            // writes — is repaired by the startup pass in
            // RoomSplitImportRepository.reconcileStuckJobs.
            splitImports.markReady(jobId, questions.size, request.occurredAtEpochMillis)
        }
        return jobId
    }

    override suspend fun createSplitRegionDrafts(
        request: SplitRegionDraftsRequest,
    ): List<CaptureDraftSummary> = withContext(Dispatchers.IO) {
        val source = database.readCanonicalSourceAsset(request.sourceAssetId)
            ?: error("Split source asset no longer exists")
        request.regions.mapIndexed { index, region ->
            val draftId = stableId(
                "batch-split-draft",
                "${request.requestId}:${request.sourceAssetId}:$index:${region.fingerprintValue()}",
            )
            database.readProblemDraft(draftId)?.toSummary() ?: run {
                val cropped = assetVault.crop(
                    source = source,
                    region = region,
                    createdAtEpochMillis = request.occurredAtEpochMillis,
                )
                try {
                    admittedWrite("登记切分草稿") {
                        database.createProblemDraft(
                            initialDraftCommand(
                                draftId = draftId,
                                sourceAsset = cropped,
                                origin = request.origin.toDbValue(),
                                occurredAtEpochMillis = request.occurredAtEpochMillis,
                                requestFingerprint = requestFingerprint(
                                    "batch-split-draft-v1",
                                    request.requestId,
                                    request.sourceAssetId,
                                    index.toString(),
                                    region.fingerprintValue(),
                                    cropped.contentSha256,
                                ),
                            ),
                        )
                    }.draft.toSummary()
                } catch (failure: Exception) {
                    if (database.readCanonicalSourceAsset(cropped.sourceAssetId) == null) {
                        runCatching { assetVault.delete(cropped) }
                    }
                    throw failure
                }
            }
        }
    }

    override suspend fun confirmAndCommit(
        request: ConfirmCapturedProblemRequest,
    ): CapturedProblemCommitSummary =
        withContext(Dispatchers.IO) {
            val draft = database.readProblemDraft(request.draftId)
                ?: error("Capture draft no longer exists")
            require(draft.origin == StudyDbValue.CaptureOrigin.LIBRARY) {
                "Only mistake-library captures may be saved during confirmation"
            }
            // A8：手动建题的草稿没有照片，没有可核对的源文件；照片草稿仍在这里先
            // 逐位核对（读前失败即提交失败，fail-closed）。
            verifyDraftSourceAsset(draft)
            val expected = request.workspaceIdentity.toDatabaseExpectation()
            val suffix = confirmationStableSuffix(request.workspaceIdentity)
            val outcome = admittedWrite("保存题目") {
                database.confirmAndCommitProblemDraftFromWorkspace(
                    ConfirmAndCommitProblemDraftFromWorkspaceCommand(
                        workspace = expected,
                        commit = CommitProblemDraftCommand(
                            commandId = "commit-$suffix",
                            draftId = request.draftId,
                            expectedRevisionNumber = expected.basisRevisionNumber + 1,
                            problemId = "problem-$suffix",
                            problemRevisionId = "revision-$suffix",
                            practiceUnitId = "practice-$suffix",
                            errorBookEntryId = "entry-$suffix",
                            estimatedSeconds = DEFAULT_ESTIMATED_SECONDS,
                            committedAtEpochMillis = expected.finalOccurredAtEpochMillis,
                        ),
                    ),
                )
            }
            val receipt = outcome.commit.receipt
            val summary = CapturedProblemCommitSummary(
                draftId = request.draftId,
                problemId = receipt.problemId,
                problemRevisionId = receipt.problemRevisionId,
                practiceUnitId = receipt.practiceUnitId,
                errorBookEntryId = receipt.errorBookEntryId,
                created = outcome.commit.created,
                reusedExistingProblem = outcome.reusedExistingProblem,
            )
            // 切分台账的提交回执（T4/AUD-03）：**这一份草稿真的入库了**是 SAVED 的唯一依据，
            // 所以这一笔写在拿到回执的地方，而不是等界面观察到"保存成功"。两个反面都是真失败：
            // 提前预标会把没交的题显示成已录入；放在界面事件里则可能"题已经进错题本、台账还写
            // 待提交"（提交落库与界面事件之间被杀进程）。不是切分来的草稿这里什么都不会命中。
            // 放在重绘之前：重绘要等模型轮，标 SAVED 不该被它拖住。
            recordSplitImportCommit(request.draftId, expected.finalOccurredAtEpochMillis)
            // Model-decided clean redraw: the model looks at the photo and decides
            // whether it is figure-bearing. Only WITH_FIGURE problems are redrawn;
            // text-only problems keep the original. Never blocks or fails the commit —
            // a missing/failing model, generator, or classify round leaves the revision
            // with the original photo only.
            // A8：空源草稿没有照片可用于图型分类/重绘；只有照片提交才跑这一轮。
            if (outcome.commit.created) {
                draft.sourceAsset?.let { sourceAsset ->
                    // WG-02：提交把工作区文档落成确认修订，这里按当前修订读回，转写期的
                    // 图形引用随文档一起走到提交侧（读不到就按缺省走分类，fail-closed）。
                    val committedDocument = database.readProblemDraft(request.draftId)
                        ?.currentRevision?.questionDocument
                    decideAndRedraw(
                        sourceAsset = sourceAsset,
                        revisionId = receipt.problemRevisionId,
                        subjectId = draft.draftId,
                        committedDocument = committedDocument,
                    )
                }
            }
            summary
        }

    /**
     * Runs one clean-redraw job for a just-committed problem revision (AUD-09).
     *
     * 触发范围口径（测试同批钉住）：**只有提交成功（`created == true`）触发**；纯文字题
     * （TEXT_ONLY）**不动作**——分类轮判定之后作业直接落 `SUCCEEDED`，不生成、不挂接。
     *
     * WG-02（4E）：[committedDocument] 是提交落库的那份题面文档。转写期若已带同型
     * proposal，按 [captureParseFigureDecision] 复用：可执行/无需生成照常建作业（分类被
     * 短路，不重复判）；NEED_SOURCE 先准备源、方法未接通（JS）仅记录——两种都不建作业行、
     * 不出网，也不伪报完成。TEXT_ONLY/WITH_FIGURE 只是最下游 runner 的既有路由位，
     * **不决定生成方法**（方法由 proposal 携带，能力门在执行侧）。
     *
     * 装配了 [cleanRedrawScope] 时整段作业进后台（提交调用不等它：分类轮与生成轮都可能出网，
     * 这正是"保存要快、作业慢慢做"的既有取舍）；没装配时内联（测试路径）。两条路径都
     * fail-closed：作业的失败只落台账与日志，绝不把已经落库的提交改判成失败。
     */
    private suspend fun decideAndRedraw(
        sourceAsset: CanonicalSourceAssetRecord,
        revisionId: String,
        subjectId: String,
        committedDocument: CapturedQuestionDocument?,
    ) {
        // 没有模型任务链 = 这个装配根本不发模型轮（与 `captureEgressAllowed` 同一口径的
        // 装配侧门）：不建作业行、不记账——没有尝试过就没有欠账。
        if (modelTasks == null) return
        when (captureParseFigureDecision(committedDocument, sourceAsset)) {
            is CaptureParseFigureDecision.ExecuteProposal -> Unit
            CaptureParseFigureDecision.NoFigureNeeded -> Unit
            CaptureParseFigureDecision.NeedsSourcePreparation -> {
                Log.i(TAG, "Clean redraw for $revisionId deferred: transcription judged NEED_SOURCE")
                return
            }
            CaptureParseFigureDecision.MethodUnavailable -> {
                Log.i(
                    TAG,
                    "Clean redraw for $revisionId skipped: transcription picked an unavailable method",
                )
                return
            }
            CaptureParseFigureDecision.NeedsJudgment -> Unit
        }
        val identity = CleanRedrawTaskIdentity(
            revisionId = revisionId,
            sourceAssetId = sourceAsset.sourceAssetId,
            subjectId = subjectId,
        )
        val scope = cleanRedrawScope
        if (scope != null) {
            scope.launch { runCleanRedrawJob(identity) }
        } else {
            runCleanRedrawJob(identity)
        }
    }

    /**
     * 跑一次净化作业并把结局**记录下来**（AUD-09 ⑤："返回值不再丢弃"）。
     *
     * 不吞取消（进程/作用域收尾不是失败）；其余异常只记录——提交早已落库，作业的意外
     * 失败不许把它改判成失败。行本身留在台账里，由下次启动的对账按尝试上限续跑。
     */
    private suspend fun runCleanRedrawJob(identity: CleanRedrawTaskIdentity) {
        val outcome = try {
            cleanRedrawTasks.run(identity)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Clean redraw ${identity.revisionId} failed before its ledger write", failure)
            return
        }
        Log.i(TAG, "Clean redraw ${identity.revisionId} -> $outcome")
    }

    /**
     * AUD-09 ④ 启动对账：接上一进程留下的净化作业接着做完（`PENDING`/`FAILED` 且尝试次数
     * 未耗尽），返回本次**实际动过**的行数。
     *
     * [staleBeforeEpochMillis] 是租约判据（应用传"本进程启动时刻"）：本进程刚发起的作业不会被
     * 对账抢走双跑（那会重复付费），而上一进程被杀留下的行一定早于它。出网门关着时一行也不动
     * （fail-closed）——留待下次启动。
     */
    override suspend fun resumePendingCleanRedraws(
        staleBeforeEpochMillis: Long,
    ): Int = withContext(Dispatchers.IO) {
        require(staleBeforeEpochMillis >= 0) {
            "A clean redraw resume cutoff must not be negative"
        }
        val processed = try {
            cleanRedrawTasks.resumePending(staleBeforeEpochMillis = staleBeforeEpochMillis)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Clean redraw resume pass failed", failure)
            0
        }
        if (processed > 0) {
            Log.i(TAG, "Resumed $processed clean redraw task(s)")
        }
        processed
    }

    /** 分类轮（AUD-09 ①③）：终端快照的产物是分类判断才认；失败给 null（调用方落失败码）。 */
    private suspend fun classifyProblemKind(request: ModelTaskRequest): ImagePipelineProblemKind? {
        val tasks = modelTasks ?: return null
        return try {
            val terminal = tasks.execute(request).last()
            if (terminal.status != ModelTaskStatus.SUCCEEDED) return null
            (terminal.output as? ImagePipelineClassifyOutput)?.problemKind
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** 4E WG-03 前的旧签名：生产链已改走 [attachCleanRedrawArtifact]；本体重持原实现（字节版无外部 sha 声明可核对）。 */
    override suspend fun attachCleanRedrawImage(
        problemRevisionId: String,
        cleanImageBytes: ByteArray,
        cleanImageMimeType: String,
    ): Boolean = withContext(Dispatchers.IO) {
        require(cleanImageMimeType == "image/jpeg" || cleanImageMimeType == "image/png") {
            "Clean redraw must be a JPEG or PNG"
        }
        // A2：重绘图也是**模型生成的图**——sourceType 用 GENERATED_FIGURE（与工具链同值），
        // 编号按输入字节的 sha 稳定派生（同一张重绘重复落盘是同一行同一文件），并把隐式 AI
        // 标识写进文件字节；canonical 行 + CLEAN_IMAGE 引用由 attachCleanRedrawAsset 建立。
        val figureId = "clean-" + sha256Hex(cleanImageBytes)
        val asset = assetVault.persistCleanImageBytes(
            bytes = cleanImageBytes,
            mimeType = cleanImageMimeType,
            sourceType = StudyDbValue.SourceAssetType.GENERATED_FIGURE,
            createdAtEpochMillis = System.currentTimeMillis(),
            provenance = GeneratedFigureProvenance(
                model = OpenAiImageGenerationChannel.DEFAULT_MODEL_ID,
                figureId = figureId,
                purpose = "CLEAN_REDRAW",
            ),
            figureIdentity = figureId,
        )
        admittedWrite("挂接重绘图") {
            database.attachCleanRedrawAsset(
                revisionId = problemRevisionId,
                asset = asset,
            )
        }
    }

    override suspend fun attachCleanRedrawArtifact(
        problemRevisionId: String,
        artifact: FigureArtifactRef,
    ): Boolean = withContext(Dispatchers.IO) {
        // 4E WG-03：挂接按**类型化引用**分流——canonical 图片先核对（生成侧声明的内容 sha
        // 必须与要落盘的字节逐位一致），核对通过才落盘并绑定题目修订；provenance 按真实
        // 方法/模型填写，不再从裸字节里硬编码猜。JS 快照（4E.2 前）没有挂接路径，如实拒绝。
        when (artifact) {
            is FigureArtifactRef.CanonicalImage -> {
                val cleanImageBytes = artifact.imageBytes()
                val cleanImageMimeType = artifact.mimeType
                require(cleanImageMimeType == "image/jpeg" || cleanImageMimeType == "image/png") {
                    "Clean redraw must be a JPEG or PNG"
                }
                // 核对通过才绑定：字节在生成与挂接之间被替换/截断时，声明的 sha 对不上——
                // 不落盘、不挂接，由调用方按既有失败码处置（绝不把换了内容的字节挂成"这张图"）。
                if (sha256Hex(cleanImageBytes) != artifact.contentSha256) {
                    Log.w(TAG, "Clean redraw bytes no longer match their artifact sha; refusing to attach")
                    return@withContext false
                }
                // A2：重绘图也是**模型生成的图**——sourceType 用 GENERATED_FIGURE（与工具链同值），
                // 编号按内容 sha 稳定派生（同一张重绘重复落盘是同一行同一文件），并把隐式 AI
                // 标识写进文件字节；canonical 行 + CLEAN_IMAGE 引用由 attachCleanRedrawAsset 建立。
                val figureId = "clean-" + artifact.contentSha256
                val asset = assetVault.persistCleanImageBytes(
                    bytes = cleanImageBytes,
                    mimeType = cleanImageMimeType,
                    sourceType = StudyDbValue.SourceAssetType.GENERATED_FIGURE,
                    createdAtEpochMillis = System.currentTimeMillis(),
                    provenance = GeneratedFigureProvenance(
                        // 按真实方法填写：provider 报了模型版本就用它；没报就用这次请求
                        // 实际发往的模型（edits 通道默认模型），不猜第三个名字。
                        model = artifact.modelId ?: OpenAiImageGenerationChannel.DEFAULT_MODEL_ID,
                        figureId = figureId,
                        purpose = "CLEAN_REDRAW",
                    ),
                    figureIdentity = figureId,
                )
                admittedWrite("挂接重绘图") {
                    database.attachCleanRedrawAsset(
                        revisionId = problemRevisionId,
                        asset = asset,
                    )
                }
            }

            is FigureArtifactRef.JsSnapshot -> {
                // 4E.2 之前没有任何 JS 挂接路径（JS 仍 UNAVAILABLE）：如实拒绝，不把快照
                // 冒充成图片资产。返回 false → 执行器按既有语义落 SUPERSEDED。
                Log.w(TAG, "Clean redraw produced a JS snapshot, which has no attach path before 4E.2")
                false
            }
        }
    }

    override suspend fun confirmForTutoring(
        request: ConfirmCapturedProblemRequest,
    ): ConfirmedTutorSession = withContext(Dispatchers.IO) {
        val draft = database.readProblemDraft(request.draftId)
            ?: error("Capture draft no longer exists")
        require(draft.origin == StudyDbValue.CaptureOrigin.TUTOR) {
            "Only tutor captures may create a tutor session"
        }
        // A8：空源草稿（手动建题）没有照片可核对。讲题会话本身仍要求照片（模型要看图），
        // 数据库确认口会以 `canonical_source_asset` 冲突码拒绝——这里不把空源读成一张假图。
        verifyDraftSourceAsset(draft)
        val expected = request.workspaceIdentity.toDatabaseExpectation()
        admittedWrite("保存讲题题目") {
            database.confirmTutorSessionFromWorkspace(
                ConfirmTutorSessionFromWorkspaceCommand(
                    workspace = expected,
                    sessionId = "tutor-session-${confirmationStableSuffix(request.workspaceIdentity)}",
                ),
            )
        }.session.toDomainTutorSession()
    }

    override suspend fun readTutorSession(sessionId: String): ConfirmedTutorSession? =
        withContext(Dispatchers.IO) {
            require(sessionId.isNotBlank()) { "Tutor session id must not be blank" }
            database.readTutorSession(sessionId)?.toDomainTutorSession()
        }

    override suspend fun readTutorSessionSheetBytes(sessionId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            require(sessionId.isNotBlank()) { "Tutor session id must not be blank" }
            val session = database.readTutorSession(sessionId)?.toDomainTutorSession()
                ?: return@withContext null
            // 出网前核对（2026-09-14）：题面字节必须与**规范记录**逐位一致。此前按
            // session.sourceImageUri 直接读文件，是图片链上唯一还按"路径"取字节的地方——
            // 磁盘上的文件被替换或损坏时，这些字节会被原样 POST 给模型；而其它出网路径
            // 一律经 vault.resolve(record) 核对 sha256 与字节数后才读。
            // 记录缺失或校验不过 → null：调用方按"没有图"处理，这条链本就 fail-closed。
            val record = database.readProblemDraft(session.draftId)?.sourceAsset
                ?: return@withContext null
            runCatching { assetVault.resolve(record).readBytes() }.getOrNull()
        }

    override suspend fun saveTutorSession(
        request: SaveTutorSessionRequest,
    ): CapturedProblemCommitSummary = withContext(Dispatchers.IO) {
        val session = database.readTutorSession(request.sessionId)
            ?: error("Tutor session no longer exists")
        assetVault.resolve(session.sourceAsset)
        val suffix = stableSuffix(request.requestId)
        val outcome = admittedWrite("保存讲题会话") {
            database.commitTutorSession(
                CommitTutorSessionCommand(
                    sessionId = request.sessionId,
                    commit = CommitProblemDraftCommand(
                        commandId = "commit-$suffix",
                        draftId = session.draftId,
                        expectedRevisionNumber = session.draftRevisionNumber,
                        problemId = "problem-$suffix",
                        problemRevisionId = "revision-$suffix",
                        practiceUnitId = "practice-$suffix",
                        errorBookEntryId = "entry-$suffix",
                        estimatedSeconds = DEFAULT_ESTIMATED_SECONDS,
                        committedAtEpochMillis = request.occurredAtEpochMillis,
                    ),
                ),
            )
        }
        CapturedProblemCommitSummary(
            draftId = session.draftId,
            problemId = outcome.commit.receipt.problemId,
            problemRevisionId = outcome.commit.receipt.problemRevisionId,
            practiceUnitId = outcome.commit.receipt.practiceUnitId,
            errorBookEntryId = outcome.commit.receipt.errorBookEntryId,
            created = outcome.commit.created,
            reusedExistingProblem = outcome.reusedExistingProblem,
        ).also { summary ->
            // 同一笔回执语义（T4/AUD-03）：讲题来源的切分题在会话保存入库时才算真的进了错题本
            // ——「结束讲解不保存」走 endTutorSessionWithoutSaving，这里不会被调到。
            recordSplitImportCommit(session.draftId, request.occurredAtEpochMillis)
            // Model-decided clean redraw for a tutor session saved into the
            // mistake book; identical fail-closed semantics to library commits.
            if (summary.created) {
                decideAndRedraw(
                    sourceAsset = session.sourceAsset,
                    revisionId = summary.problemRevisionId,
                    subjectId = session.draftId,
                    committedDocument = session.confirmedRevision.questionDocument,
                )
            }
        }
    }

    /**
     * 把「这份草稿真的入库了」写回切分台账（T4/AUD-03）。台账没配（测试里的非切分装配）
     * 或这份草稿不是切分来的，这一笔就什么也不做——回执落在台账之外不是错误。
     *
     * 不吞异常：这里的失败是数据库失败，不是"这份草稿不是切分来的"；静默吞掉会让一道已经
     * 入库的题永远显示待提交，正是本轨要消灭的那种假象。
     */
    private suspend fun recordSplitImportCommit(draftId: String, occurredAtEpochMillis: Long) {
        val ledger = splitImports ?: return
        admittedWrite("记录切分提交回执") {
            ledger.recordCommittedDraft(draftId, occurredAtEpochMillis)
        }
    }

    override suspend fun endTutorSessionWithoutSaving(
        request: EndTutorSessionWithoutSaveRequest,
    ): EndTutorSessionWithoutSaveResult = withContext(Dispatchers.IO) {
        val result = admittedWrite("结束讲题会话") {
            database.endTutorSession(
                EndTutorSessionCommand(
                    sessionId = request.sessionId,
                    endedAtEpochMillis = request.occurredAtEpochMillis,
                ),
            )
        }
        EndTutorSessionWithoutSaveResult(
            sessionId = result.sessionId,
            draftId = result.draftId,
            endedAtEpochMillis = result.endedAtEpochMillis,
            created = result.created,
        )
    }

    private fun TutorSessionRecord.toDomainTutorSession(): ConfirmedTutorSession {
        require(origin == StudyDbValue.CaptureOrigin.TUTOR) {
            "Tutor session refers to a non-tutor capture"
        }
        val subject = confirmedRevision.subject
            ?: error("Tutor session has no confirmed subject")
        val sourceFile = assetVault.resolve(sourceAsset)
        return ConfirmedTutorSession(
            sessionId = sessionId,
            draftId = draftId,
            draftRevisionNumber = draftRevisionNumber,
            subject = subject,
            title = confirmedRevision.title,
            questionDocument = confirmedRevision.questionDocument,
            sourceImageUri = Uri.fromFile(sourceFile).toString(),
            createdAtEpochMillis = createdAtEpochMillis,
            isSaved = commitReceipt != null,
            isEndedWithoutSave = draftStatus == StudyDbValue.ProblemDraftStatus.ABANDONED,
            errorBookEntryId = commitReceipt?.errorBookEntryId,
        )
    }

    private fun PendingCaptureDraftRecord.toPendingCaptureItem(): PendingCaptureItem {
        val workspaceSnapshot = editWorkspace?.toDomainWorkspaceSnapshot()
        val workspace = workspaceSnapshot?.workspace
        val sessionId = validTutorSessionId()
        // A8：空源不是"原图暂时打不开"——手动草稿从创建起就没有图。只有照片草稿
        // 才做文件可用性判定；否则会被误标成 SOURCE_UNAVAILABLE。
        val sourceAsset = draft.sourceAsset
        val sourceAvailable = sourceAsset == null ||
            runCatching { assetVault.resolve(sourceAsset) }.isSuccess
        val stage = when {
            !sourceAvailable -> PendingCaptureStage.SOURCE_UNAVAILABLE
            sessionId != null -> PendingCaptureStage.TUTOR_SESSION_READY
            else -> stageFor(validatedTasks())
        }
        return PendingCaptureItem(
            draftId = draft.draftId,
            origin = draft.origin.toDomainOrigin(),
            subject = if (workspace != null) workspace.subject else draft.currentRevision.subject,
            title = workspace?.workingDocument?.document?.title
                ?.takeIf(String::isNotBlank)
                ?: if (workspace == null) draft.currentRevision.title else "新拍题目",
            currentRevisionNumber = draft.currentRevision.revisionNumber,
            updatedAtEpochMillis = maxOf(
                draft.updatedAtEpochMillis,
                workspaceSnapshot?.updatedAtEpochMillis ?: 0,
            ),
            stage = stage,
            tutorSessionId = sessionId.takeIf {
                stage == PendingCaptureStage.TUTOR_SESSION_READY
            },
            hasSourceImage = sourceAsset != null,
        )
    }

    private fun PendingCaptureDraftRecord.toResumableCaptureDraft(): ResumableCaptureDraft {
        val sourcePages = draft.toDomainSourcePages()
        // A8：空源草稿没有文件可解析——源图字段留空，交给读取侧按"没有照片"处理
        // （不是"照片丢了"，那条是照片草稿的 SOURCE_UNAVAILABLE）。
        val sourceFile = draft.sourceAsset?.let { assetVault.resolve(it) }
        val tasks = validatedTasks()
        val workspaceSnapshot = editWorkspace?.toDomainWorkspaceSnapshot()
        val workspace = workspaceSnapshot?.workspace
        val document = workspace?.workingDocument ?: draft.currentRevision.questionDocument
        val title = workspace?.workingDocument?.document?.title
            ?.takeIf(String::isNotBlank)
            ?: if (workspace == null) draft.currentRevision.title else "新拍题目"
        return ResumableCaptureDraft(
            draftId = draft.draftId,
            origin = draft.origin.toDomainOrigin(),
            sourceImageUri = sourceFile?.let { Uri.fromFile(it).toString() },
            sourceAssetId = draft.sourceAsset?.sourceAssetId,
            sourceAssetSha256 = draft.sourceAsset?.contentSha256,
            sourceWidth = draft.sourceAsset?.width,
            sourceHeight = draft.sourceAsset?.height,
            sourceByteSize = draft.sourceAsset?.byteSize,
            sourcePages = sourcePages,
            draftCreatedAtEpochMillis = draft.createdAtEpochMillis,
            currentRevisionNumber = draft.currentRevision.revisionNumber,
            currentRevisionDocumentFingerprint = draft.currentRevision.documentFingerprint,
            currentRevisionCreatedAtEpochMillis = draft.currentRevision.createdAtEpochMillis,
            subject = if (workspace != null) workspace.subject else draft.currentRevision.subject,
            title = title,
            questionDocument = document,
            transcription = QuestionDocumentMarkdownProjection.project(document.document).trim(),
            writingLayer = document.captureWritingLayer(),
            latestAssessmentTask = tasks.assessment,
            sourcePageAssessmentTasks = tasks.assessments,
            latestParseTask = tasks.parse,
            tutorSessionId = validTutorSessionId(),
            workspace = workspaceSnapshot,
            updatedAtEpochMillis = maxOf(
                draft.updatedAtEpochMillis,
                workspaceSnapshot?.updatedAtEpochMillis ?: 0,
            ),
        )
    }

    private suspend fun createInitialDraft(
        draftId: String,
        request: CaptureDraftImportRequest,
        imported: CanonicalSourceAssetRecord?,
    ): ProblemDraftWriteResult {
        return admittedWrite("登记新草稿") {
            database.createProblemDraft(
                initialDraftCommand(
                    draftId = draftId,
                    sourceAsset = imported,
                    origin = request.origin.toDbValue(),
                    occurredAtEpochMillis = request.occurredAtEpochMillis,
                    requestFingerprint = if (imported == null) {
                        manualImportRequestFingerprint(request)
                    } else {
                        importRequestFingerprint(request, checkNotNull(imported))
                    },
                ),
            )
        }
    }

    /**
     * 新建草稿的初始修订。
     *
     * [sourceAsset] 为 null 是 A8 的**手动建题**形态：没有照片、没有页 0 绑定，
     * 题干块的 provenance 是 `USER_TRANSCRIPTION`（空 source_asset_id / 无区域是诚实形态）。
     * **只在这个 provenance 上放行**；照片链的初始块仍是 `IMPORTED_STRUCTURE` + 源图 + 全图区域。
     */
    private fun initialDraftCommand(
        draftId: String,
        sourceAsset: CanonicalSourceAssetRecord?,
        origin: String,
        occurredAtEpochMillis: Long,
        requestFingerprint: String,
    ): CreateProblemDraftCommand {
        val manual = sourceAsset == null
        val initialDocument = CapturedQuestionDocument(
            document = QuestionDocument(
                id = "document-$draftId",
                blocks = listOf(ContentBlock.Paragraph(id = "stem", markdown = "")),
            ),
            blockEvidence = listOf(
                if (manual) {
                    QuestionBlockEvidence(
                        blockId = "stem",
                        sourceAssetId = "",
                        sourceRegion = null,
                        writingLayer = WritingLayer.UNKNOWN,
                        provenance = QuestionBlockProvenance.USER_TRANSCRIPTION,
                        reviewStatus = QuestionBlockReviewStatus.NEEDS_REVIEW,
                        producerVersion = null,
                    )
                } else {
                    QuestionBlockEvidence(
                        blockId = "stem",
                        sourceAssetId = checkNotNull(sourceAsset).sourceAssetId,
                        sourceRegion = FULL_IMAGE_REGION,
                        writingLayer = WritingLayer.UNKNOWN,
                        provenance = QuestionBlockProvenance.IMPORTED_STRUCTURE,
                        reviewStatus = QuestionBlockReviewStatus.NEEDS_REVIEW,
                        producerVersion = CAPTURE_IMPORT_VERSION,
                    )
                },
            ),
        )
        val revision = ProblemDraftRevisionRecord(
            draftId = draftId,
            revisionNumber = 1,
            basisRevisionNumber = null,
            subject = null,
            title = "新拍题目",
            questionDocument = initialDocument,
            documentFingerprint = CapturedQuestionDocumentFingerprint.of(initialDocument),
            author = if (manual) {
                StudyDbValue.ProblemDraftAuthor.USER
            } else {
                StudyDbValue.ProblemDraftAuthor.CAPTURE_IMPORT
            },
            createdAtEpochMillis = occurredAtEpochMillis,
        )
        return CreateProblemDraftCommand(
            sourceAsset = sourceAsset,
            draftId = draftId,
            origin = origin,
            initialRevision = revision,
            requestFingerprint = requestFingerprint,
        )
    }

    private suspend fun recognizeReplacementBestEffort(
        replacement: ProblemDraftRecord,
    ): CaptureDraftSummary {
        if (replacement.currentRevision.author != StudyDbValue.ProblemDraftAuthor.CAPTURE_IMPORT) {
            return replacement.toSummary()
        }
        return try {
            recognizePendingDraft(replacement)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            replacement.toSummary(recognitionFailed = true)
        }
    }

    private suspend fun recognizePendingDraft(
        draft: ProblemDraftRecord,
    ): CaptureDraftSummary {
        // 只有 CAPTURE_IMPORT 作者的照片草稿会走到这里（手动建题的作者是 USER、
        // 空源草稿没有可识别的图）。空源仍显式 fail-closed，不许把"没有照片"
        // 读成"识别失败"以外的东西。
        val sourceAsset = checkNotNull(draft.sourceAsset) {
            "A manual draft has no source image to recognize"
        }
        val canonicalFile = assetVault.resolve(sourceAsset)
        val recognition = try {
            localTextRecognizer.recognize(
                canonicalFile = canonicalFile,
                imageWidth = sourceAsset.width,
                imageHeight = sourceAsset.height,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return draft.toSummary(recognitionFailed = true)
        }
        val document = LocalOcrQuestionDocumentMapper.map(
            draftId = draft.draftId,
            sourceAssetId = sourceAsset.sourceAssetId,
            recognition = recognition,
        )
        val revision = ProblemDraftRevisionRecord(
            draftId = draft.draftId,
            revisionNumber = draft.currentRevision.revisionNumber + 1,
            basisRevisionNumber = draft.currentRevision.revisionNumber,
            subject = null,
            title = "新拍题目",
            questionDocument = document,
            documentFingerprint = CapturedQuestionDocumentFingerprint.of(document),
            author = StudyDbValue.ProblemDraftAuthor.LOCAL_OCR,
            createdAtEpochMillis = draft.currentRevision.createdAtEpochMillis,
        )
        val revised = try {
            admittedWrite("写入识别结果") {
                database.reviseProblemDraft(
                    ReviseProblemDraftCommand(
                        draftId = draft.draftId,
                        expectedRevisionNumber = draft.currentRevision.revisionNumber,
                        revision = revision,
                    ),
                )
            }.draft
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val latest = database.readProblemDraft(draft.draftId)
            if (latest != null && latest.currentRevision.revisionNumber > draft.currentRevision.revisionNumber) {
                latest
            } else {
                throw failure
            }
        }
        return revised.toSummary()
    }

    private fun ProblemDraftRecord.toSummary(
        recognitionFailed: Boolean = false,
    ) =
        CaptureDraftSummary(
            draftId = draftId,
            sourceAssetId = sourceAsset?.sourceAssetId,
            sourceAssetSha256 = sourceAsset?.contentSha256,
            revisionNumber = currentRevision.revisionNumber,
            width = sourceAsset?.width,
            height = sourceAsset?.height,
            byteSize = sourceAsset?.byteSize,
            status = status,
            recognition = recognitionSummary(recognitionFailed),
            sourcePages = toDomainSourcePages(),
        )

    private fun ProblemDraftRecord.toDomainSourcePages(): List<CaptureSourcePage> =
        sourceAssets.map { page ->
            val asset = page.sourceAsset
            CaptureSourcePage(
                pageIndex = page.pageIndex,
                imageUri = Uri.fromFile(assetVault.resolve(asset)).toString(),
                sourceAssetId = asset.sourceAssetId,
                sourceAssetSha256 = asset.contentSha256,
                width = asset.width,
                height = asset.height,
                byteSize = asset.byteSize,
                createdAtEpochMillis = asset.createdAtEpochMillis,
            )
        }

    /**
     * 提交前对题图做逐字节核对。失败不是并发冲突：同一张坏图重试多少次都一样，
     * 所以抛专用异常，让 UI 引导用户重新拍/选图，而不是无限点重试。
     */
    private fun verifyDraftSourceAsset(draft: ProblemDraftRecord) {
        draft.sourceAsset?.let { source ->
            try {
                assetVault.resolve(source)
            } catch (failure: Exception) {
                throw CaptureSourceAssetUnreadableException(
                    "Capture source asset ${source.sourceAssetId} is unreadable",
                    failure,
                )
            }
        }
    }

    private companion object {
        const val CAPTURE_IMPORT_VERSION = "capture-import-v1"
        const val DEFAULT_ESTIMATED_SECONDS = 180
        val FULL_IMAGE_REGION = NormalizedSourceRegion(0.0, 0.0, 1.0, 1.0)

        /** 净化作业的日志标签（AUD-09 ⑤：结局要留痕，不只是"失败被吞"）。 */
        const val TAG = "CleanRedraw"
    }
}

/**
 * WG-02（4E）：转写期同型 proposal 在提交/续跑时的复用判定。
 *
 * 它消灭的具体失败：此前提交路径**无条件**再跑一次 IMAGE_PIPELINE_CLASSIFY——转写轮
 * 已经判过"这张图要生成/不需要图"，同一份判定从转写到提交被付费两次；而旧 proposal
 * 换题/重裁/源 SHA 变化后又可能被错误复用。判定只看绑定事实，不看分类输出的
 * TEXT_ONLY/WITH_FIGURE（那不决定生成方法——方法由 proposal 携带）。
 */
internal sealed interface CaptureParseFigureDecision {
    /** 已有可执行的 GENERATE(IMAGE_MODEL) proposal：直接执行，不重复分类。 */
    data class ExecuteProposal(val reference: CapturedFigureReference) : CaptureParseFigureDecision

    /** 已有 NO_FIGURE 判定：记无需生成终态（不分类、不生成、不伪报已产图）。 */
    data object NoFigureNeeded : CaptureParseFigureDecision

    /** 已有 NEED_SOURCE 判定：先准备源；不出网、不建作业（源备好后是新一次采集）。 */
    data object NeedsSourcePreparation : CaptureParseFigureDecision

    /** proposal 选了本构建未接通的方法（JS）或判 UNAVAILABLE：仅记录不执行。 */
    data object MethodUnavailable : CaptureParseFigureDecision

    /** 无 proposal 或全部失效（换题/重裁/SHA 变化）：缺省且需判定，才调 IMAGE_PIPELINE_CLASSIFY。 */
    data object NeedsJudgment : CaptureParseFigureDecision
}

/**
 * 转写期 proposal 的复用/失效判定（纯函数，JVM 可测）。
 *
 * 换题与重裁在采集链里都产生**新的规范资产**（`assetVault.crop` 生成新 assetId），源字节
 * 变化则体现为 sha 不一致——所以绑定判据 `sourceAssetId + sourceImageSha256` 同时覆盖
 * 三种失效场景，不需要额外字段。
 */
internal fun captureParseFigureDecision(
    document: CapturedQuestionDocument?,
    source: CanonicalSourceAssetRecord,
): CaptureParseFigureDecision {
    val references = document?.figureReferences.orEmpty()
    if (references.isEmpty()) return CaptureParseFigureDecision.NeedsJudgment
    val bound = references.filter {
        it.sourceAssetId == source.sourceAssetId && it.sourceImageSha256 == source.contentSha256
    }
    if (bound.isEmpty()) return CaptureParseFigureDecision.NeedsJudgment
    bound.firstOrNull {
        it.proposal.decision == FigureGenerationDecision.GENERATE &&
            it.proposal.method == FigureGenerationMethod.IMAGE_MODEL
    }?.let { return CaptureParseFigureDecision.ExecuteProposal(it) }
    if (bound.any { it.proposal.decision == FigureGenerationDecision.GENERATE }) {
        return CaptureParseFigureDecision.MethodUnavailable
    }
    if (bound.any { it.proposal.decision == FigureGenerationDecision.UNAVAILABLE }) {
        return CaptureParseFigureDecision.MethodUnavailable
    }
    if (bound.any { it.proposal.decision == FigureGenerationDecision.NEED_SOURCE }) {
        return CaptureParseFigureDecision.NeedsSourcePreparation
    }
    return CaptureParseFigureDecision.NoFigureNeeded
}

/**
 * 分类轮的 WG-02 短路：净化作业按修订/源图建分类请求前，先读当前题面文档里的同型
 * proposal；与该源图绑定一致时直接给 runner 它需要的路由位，**不派发分类模型轮**。
 *
 * 返回的 WITH_FIGURE/TEXT_ONLY 只是 `CleanRedrawTaskRunner` 的既有路由位（WITH_FIGURE
 * →继续生成、TEXT_ONLY →作业完成不生成）；生成方法由 proposal 携带，能力/预算门在
 * 执行侧（coordinator/账本），分类结果**不**决定方法。绑定不匹配（SHA 变化/换题/重裁）、
 * 文档读不出、或请求不带草稿身份时，退回真实分类（[needsJudgment]）——fail-closed。
 */
internal suspend fun resolveCleanRedrawClassifyKind(
    request: ModelTaskRequest,
    readCommittedDocument: suspend (String) -> CapturedQuestionDocument?,
    needsJudgment: suspend () -> ImagePipelineProblemKind?,
): ImagePipelineProblemKind? {
    val input = request.input as? ImagePipelineClassifyInput
        ?: return needsJudgment()
    val draftId = input.subjectIdOverride ?: return needsJudgment()
    val document = try {
        readCommittedDocument(draftId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    val bound = document?.figureReferences.orEmpty().filter {
        it.sourceAssetId == input.sourceAssetId && it.sourceImageSha256 == input.sourceImageSha256
    }
    bound.firstOrNull {
        it.proposal.decision == FigureGenerationDecision.GENERATE &&
            it.proposal.method == FigureGenerationMethod.IMAGE_MODEL
    }?.let { return ImagePipelineProblemKind.WITH_FIGURE }
    if (
        bound.isNotEmpty() &&
        bound.all { it.proposal.decision == FigureGenerationDecision.NO_FIGURE }
    ) {
        return ImagePipelineProblemKind.TEXT_ONLY
    }
    return needsJudgment()
}

object CaptureWorkflowRepositoryFactory {
    fun create(
        context: Context,
        database: StudyDatabasePort,
        cleanRedraw: CleanImageGenerator? = null,
        cleanRedrawScope: CoroutineScope? = null,
        modelTasks: ModelTaskRepository? = null,
        captureEgressAllowed: () -> Boolean = { false },
        splitImports: RoomSplitImportRepository? = null,
        writeGate: BackupWriteGate = BackupWriteGate.shared,
    ): CaptureWorkflowRepository =
        RoomCaptureWorkflowRepository(
            database = database,
            assetVault = AndroidCanonicalAssetVault(context.applicationContext),
            localTextRecognizer = MlKitChineseQuestionTextRecognizer(context.applicationContext),
            cleanRedraw = cleanRedraw,
            cleanRedrawScope = cleanRedrawScope,
            modelTasks = modelTasks,
            captureEgressAllowed = captureEgressAllowed,
            splitImports = splitImports,
            writeGate = writeGate,
        )
}
