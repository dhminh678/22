package com.lttbdd.socialagent.data.review

import android.content.Context
import androidx.room.withTransaction
import com.lttbdd.socialagent.core.database.AppDatabase
import com.lttbdd.socialagent.core.database.dao.DraftDao
import com.lttbdd.socialagent.core.database.entity.DraftEntity
import com.lttbdd.socialagent.core.database.toEntity
import com.lttbdd.socialagent.core.database.toModel
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.data.ai.DraftImageFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Kết quả phê duyệt bản nháp gắn với phiên bản nội dung người dùng đã xem. */
sealed interface DraftApprovalResult {
    data class Approved(val draft: Draft) : DraftApprovalResult
    /** Nội dung bản nháp trong DB đã thay đổi so với nội dung người dùng đã xem trên màn hình. */
    data object ContentChanged : DraftApprovalResult
    data object EmptyContent : DraftApprovalResult
    data object NotFound : DraftApprovalResult
    data class StorageError(val cause: Throwable) : DraftApprovalResult
}

/**
 * Ngoại lệ báo hiệu bản nháp đã được lưu vào Room (với `approved = false`),
 * nhưng ghi mục lịch sử phiên bản tương ứng thất bại để bên gọi không âm thầm bỏ qua (#62).
 */
class DraftHistoryWriteException(
    val savedDraft: Draft,
    cause: Throwable,
) : Exception("Bản nháp đã lưu nhưng không ghi được lịch sử phiên bản", cause)

/** Kết quả cập nhật nội dung bản nháp (luôn tự động thu hồi trạng thái duyệt). */
sealed interface DraftContentUpdateResult {
    data class Updated(val draft: Draft) : DraftContentUpdateResult
    /** Nội dung bản nháp đã lưu vào Room và thu hồi duyệt, nhưng ghi mục lịch sử phiên bản thất bại. */
    data class UpdatedWithoutHistory(val draft: Draft, val cause: Throwable) : DraftContentUpdateResult
    data object EmptyContent : DraftContentUpdateResult
    data object NotFound : DraftContentUpdateResult
    data class StorageError(val cause: Throwable) : DraftContentUpdateResult
}

/** Kết quả thu hồi trạng thái duyệt bản nháp. */
sealed interface DraftRevokeResult {
    data class Revoked(val draft: Draft) : DraftRevokeResult
    data object NotFound : DraftRevokeResult
    data class StorageError(val cause: Throwable) : DraftRevokeResult
}

/**
 * Kết quả cổng kiểm duyệt trước khi bàn giao bản nháp sang hàng đợi đăng bài (F5).
 */
sealed interface PublishGateResult {
    data class ReadyToPublish(val draft: Draft) : PublishGateResult
    data class BlockedUnapproved(val draft: Draft) : PublishGateResult
    data class BlockedEmptyContent(val draft: Draft) : PublishGateResult
    data object NotFound : PublishGateResult
    data class StorageError(val cause: Throwable) : PublishGateResult
}

/**
 * Kho lưu trữ và cổng phê duyệt bản nháp (F4, Issue #33).
 *
 * Quy ước bắt buộc: mọi nguồn ghi bản nháp (agent F2 qua [saveAgentDraft], sửa tay F4 qua
 * [updateDraftContent]) phải đi qua repository này thay vì gọi `DraftDao.upsert` trực tiếp với
 * `approved = true`.
 */
interface DraftReviewRepository {

    /** Quan sát toàn bộ bản nháp cục bộ (offline-first). */
    fun observeDrafts(): Flow<List<Draft>>

    /**
     * Lưu bản nháp do AI Agent tạo ra. Luôn đảm bảo `approved = false` qua [DraftApprovalGuard]
     * để agent không bao giờ tự đăng bài chưa qua duyệt. Bản đã duyệt hoặc còn bài chưa đăng được giữ lại.
     */
    suspend fun saveAgentDraft(draft: Draft): Result<Draft>

    /**
     * Cập nhật nội dung bản nháp và đồng thời thu hồi trạng thái duyệt (`approved = false`)
     * qua [DraftApprovalGuard.onDraftContentEdited] trên bản ghi mới nhất từ DB.
     */
    suspend fun updateDraftContent(draftId: String, newText: String): DraftContentUpdateResult

    /**
     * Khôi phục nội dung bản nháp từ một phiên bản lịch sử (#62): thu hồi duyệt qua [DraftApprovalGuard]
     * và ghi nhận phiên bản mới với nguồn [DraftVersionSource.RESTORED].
     */
    suspend fun restoreDraftContent(draftId: String, newText: String): DraftContentUpdateResult =
        updateDraftContent(draftId, newText)

    /**
     * Lưu alt text của ảnh do người dùng sửa (Issue #64). Alt text được đăng kèm ảnh nên đổi alt text là đổi nội
     * dung sẽ đăng: thu hồi duyệt qua [DraftApprovalGuard.onDraftContentEdited] và ghi phiên bản
     * [DraftVersionSource.MANUAL_EDIT] (#62) gồm nội dung hiện tại cùng alt text mới.
     *
     * [altText] được chuẩn hoá bằng [ImageAltTextRules.normalize]: `null` hoặc chuỗi trắng nghĩa là không có alt
     * text. Alt text không đổi thì không ghi gì và giữ nguyên trạng thái duyệt. Giới hạn độ dài do bên gọi kiểm tra.
     */
    suspend fun updateImageAltText(draftId: String, altText: String?): DraftContentUpdateResult

    /**
     * Người dùng phê duyệt tường minh bản nháp.
     * Chỉ chấp nhận khi nội dung hiện tại trong DB vẫn khớp đúng [expectedText] mà người dùng đã xem;
     * nếu nội dung đã đổi thì trả [DraftApprovalResult.ContentChanged] để yêu cầu xem lại.
     */
    suspend fun approveDraft(draftId: String, expectedText: String): DraftApprovalResult

    /** Người dùng thu hồi trạng thái duyệt của bản nháp. */
    suspend fun revokeApproval(draftId: String): DraftRevokeResult

    /**
     * Cổng chặn cứng trước khi đăng bài (F5): luôn đọc lại trạng thái thật từ DB,
     * chỉ trả [PublishGateResult.ReadyToPublish] khi bản nháp đã được duyệt và có nội dung hợp lệ.
     */
    suspend fun requestPublish(draftId: String): PublishGateResult
}

@Singleton
class RoomDraftReviewRepository internal constructor(
    private val database: AppDatabase,
    private val draftDao: DraftDao,
    private val draftVersionStore: DraftVersionStore = NoOpDraftVersionStore,
    private val discardImage: suspend (String) -> Unit = {},
) : DraftReviewRepository {

    @Inject
    constructor(
        database: AppDatabase,
        draftVersionStore: DraftVersionStore,
        @ApplicationContext context: Context,
    ) : this(database, database.draftDao(), draftVersionStore, DraftImageFiles(context)::discard)

    override fun observeDrafts(): Flow<List<Draft>> =
        draftDao.observeAll().map { entities -> entities.map { it.toModel() } }

    override suspend fun saveAgentDraft(draft: Draft): Result<Draft> = try {
        val now = System.currentTimeMillis()
        val unapprovedDraft = DraftApprovalGuard.sanitizeAgentDraft(draft)
        val previousImageUri = database.withTransaction {
            val existing = draftDao.getById(unapprovedDraft.id)
            check(existing?.approved != true && draftDao.countPendingPosts(unapprovedDraft.id) == 0) {
                "Không thể ghi đè bản nháp đã duyệt hoặc còn bài chưa đăng"
            }
            draftDao.upsert(unapprovedDraft.toEntity(updatedAtMillis = now))
            existing?.imageUri
        }
        if (previousImageUri != null && previousImageUri != unapprovedDraft.imageUri) {
            try {
                discardImage(previousImageUri)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Dọn file cũ là thao tác phụ sau commit; bản nháp mới đã lưu thành công.
            }
        }
        try {
            if (unapprovedDraft.text.isNotBlank()) {
                draftVersionStore.recordVersion(
                    draftId = unapprovedDraft.id,
                    text = unapprovedDraft.text,
                    source = DraftVersionSource.AI_GENERATED,
                    createdAtMillis = now,
                    imageAltText = unapprovedDraft.imageAltText,
                )
            }
            Result.success(unapprovedDraft)
        } catch (ce: CancellationException) {
            throw ce
        } catch (historyError: Exception) {
            Result.failure(DraftHistoryWriteException(unapprovedDraft, historyError))
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun updateDraftContent(
        draftId: String,
        newText: String,
    ): DraftContentUpdateResult = updateDraftContentInternal(
        draftId = draftId,
        newText = newText,
        source = DraftVersionSource.MANUAL_EDIT,
    )

    override suspend fun restoreDraftContent(
        draftId: String,
        newText: String,
    ): DraftContentUpdateResult = updateDraftContentInternal(
        draftId = draftId,
        newText = newText,
        source = DraftVersionSource.RESTORED,
    )

    private suspend fun updateDraftContentInternal(
        draftId: String,
        newText: String,
        source: DraftVersionSource,
    ): DraftContentUpdateResult = try {
        if (newText.isBlank()) {
            DraftContentUpdateResult.EmptyContent
        } else {
            val freshEntity = draftDao.getById(draftId)
            if (freshEntity == null) {
                DraftContentUpdateResult.NotFound
            } else {
                val now = System.currentTimeMillis()
                val editedModel = DraftApprovalGuard.onDraftContentEdited(
                    freshEntity.toModel().copy(text = newText),
                )
                val updatedEntity = freshEntity.copy(
                    text = editedModel.text,
                    approved = editedModel.approved,
                    updatedAtMillis = now,
                )
                draftDao.upsert(updatedEntity)
                recordEditHistory(previous = freshEntity, saved = updatedEntity, source = source)
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        DraftContentUpdateResult.StorageError(e)
    }

    override suspend fun updateImageAltText(
        draftId: String,
        altText: String?,
    ): DraftContentUpdateResult = try {
        val freshEntity = draftDao.getById(draftId)
        val normalized = ImageAltTextRules.normalize(altText)
        when {
            freshEntity == null -> DraftContentUpdateResult.NotFound
            // Không đổi gì thì không thu hồi duyệt và không ghi lịch sử.
            freshEntity.imageAltText == normalized -> DraftContentUpdateResult.Updated(freshEntity.toModel())
            else -> {
                val editedModel = DraftApprovalGuard.onDraftContentEdited(
                    freshEntity.toModel().copy(imageAltText = normalized),
                )
                val updatedEntity = freshEntity.copy(
                    imageAltText = editedModel.imageAltText,
                    approved = editedModel.approved,
                    updatedAtMillis = System.currentTimeMillis(),
                )
                draftDao.upsert(updatedEntity)
                recordEditHistory(
                    previous = freshEntity,
                    saved = updatedEntity,
                    source = DraftVersionSource.MANUAL_EDIT,
                )
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        DraftContentUpdateResult.StorageError(e)
    }

    /**
     * Ghi lịch sử phiên bản (#62) sau khi Room đã lưu [saved]. Lỗi ghi lịch sử không hoàn tác bản nháp đã lưu mà
     * trả [DraftContentUpdateResult.UpdatedWithoutHistory] để bên gọi báo cho người dùng.
     */
    private suspend fun recordEditHistory(
        previous: DraftEntity,
        saved: DraftEntity,
        source: DraftVersionSource,
    ): DraftContentUpdateResult {
        val savedDraft = saved.toModel()
        return try {
            // Nếu bản nháp tồn tại từ trước khi có lịch sử phiên bản, lưu bản chụp gốc trước bản mới.
            if (previous.text.isNotBlank() && draftVersionStore.getVersions(saved.id).isEmpty()) {
                draftVersionStore.recordVersion(
                    draftId = saved.id,
                    text = previous.text,
                    source = DraftVersionSource.INITIAL,
                    createdAtMillis = previous.updatedAtMillis,
                    imageAltText = previous.imageAltText,
                )
            }
            // Phiên bản nội dung trống không khôi phục được (#62) nên không ghi.
            if (saved.text.isNotBlank()) {
                draftVersionStore.recordVersion(
                    draftId = saved.id,
                    text = saved.text,
                    source = source,
                    createdAtMillis = saved.updatedAtMillis,
                    imageAltText = saved.imageAltText,
                )
            }
            DraftContentUpdateResult.Updated(savedDraft)
        } catch (ce: CancellationException) {
            throw ce
        } catch (historyError: Exception) {
            DraftContentUpdateResult.UpdatedWithoutHistory(savedDraft, historyError)
        }
    }

    override suspend fun approveDraft(
        draftId: String,
        expectedText: String,
    ): DraftApprovalResult = try {
        val freshEntity = draftDao.getById(draftId)
        when {
            freshEntity == null -> DraftApprovalResult.NotFound
            freshEntity.text != expectedText -> DraftApprovalResult.ContentChanged
            freshEntity.text.isBlank() -> DraftApprovalResult.EmptyContent
            else -> {
                val approvedEntity = freshEntity.copy(
                    approved = true,
                    updatedAtMillis = System.currentTimeMillis(),
                )
                draftDao.upsert(approvedEntity)
                DraftApprovalResult.Approved(approvedEntity.toModel())
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        DraftApprovalResult.StorageError(e)
    }

    override suspend fun revokeApproval(draftId: String): DraftRevokeResult = try {
        val freshEntity = draftDao.getById(draftId)
        if (freshEntity == null) {
            DraftRevokeResult.NotFound
        } else {
            val revokedEntity = freshEntity.copy(
                approved = false,
                updatedAtMillis = System.currentTimeMillis(),
            )
            draftDao.upsert(revokedEntity)
            DraftRevokeResult.Revoked(revokedEntity.toModel())
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        DraftRevokeResult.StorageError(e)
    }

    override suspend fun requestPublish(draftId: String): PublishGateResult = try {
        val draft = draftDao.getById(draftId)?.toModel()
        if (draft == null) {
            PublishGateResult.NotFound
        } else {
            when (DraftApprovalGuard.checkPublishEligibility(draft)) {
                PublishEligibility.Allowed -> PublishGateResult.ReadyToPublish(draft)
                PublishEligibility.BlockedNotApproved -> PublishGateResult.BlockedUnapproved(draft)
                PublishEligibility.BlockedEmptyContent -> PublishGateResult.BlockedEmptyContent(draft)
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        PublishGateResult.StorageError(e)
    }
}
