package com.lttbdd.socialagent.feature.review

import com.lttbdd.socialagent.core.database.dao.DraftDao
import com.lttbdd.socialagent.core.database.dao.PostDao
import com.lttbdd.socialagent.core.database.toModel
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.core.model.PostStatus
import com.lttbdd.socialagent.data.review.DraftContentUpdateResult
import com.lttbdd.socialagent.data.review.DraftReviewRepository
import com.lttbdd.socialagent.data.review.ImageAltTextRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Kết quả lưu bản nháp đã chỉnh sửa thủ công. */
sealed interface DraftSaveResult {
    data class Saved(val draft: Draft) : DraftSaveResult
    /** Nội dung đã lưu vào Room và thu hồi duyệt, nhưng ghi mục lịch sử phiên bản thất bại (#62). */
    data class SavedWithoutHistory(val draft: Draft, val cause: Throwable) : DraftSaveResult
    data object NotFound : DraftSaveResult
    data object BlockedBlankContent : DraftSaveResult
    data object BlockedOverLimit : DraftSaveResult
    data object BlockedByActivePublish : DraftSaveResult
    /** Chỉ dùng khi lưu alt text (#64): bản nháp không có ảnh nên không có gì để mô tả. */
    data object BlockedNoImage : DraftSaveResult
    data class StorageError(val cause: Throwable) : DraftSaveResult
}

/**
 * Kho dữ liệu đọc và lưu bản nháp đã chỉnh sửa thủ công (F4, Issue #34).
 */
interface DraftEditorRepository {

    suspend fun getDraft(draftId: String): Draft?

    /** Kiểm tra bản nháp có bài đăng đang chờ ([PostStatus.QUEUED]) hoặc đang đăng ([PostStatus.PUBLISHING]). */
    suspend fun hasActivePublishingPosts(draftId: String): Boolean

    /**
     * Lưu nội dung người dùng sửa tay vào DB cục bộ theo đúng [draftId].
     * Thực hiện kiểm tra riêng của #34 (chặn khi có bài đang đăng, rỗng, vượt giới hạn theo `draft.channel`)
     * rồi ủy quyền ghi và thu hồi duyệt qua [DraftReviewRepository.updateDraftContent] (#33).
     */
    suspend fun saveEditedDraft(draftId: String, newText: String): DraftSaveResult

    /**
     * Lưu alt text người dùng sửa cho ảnh của bản nháp (Issue #64). `null` hoặc chuỗi trắng nghĩa là không có alt
     * text. Kiểm tra như [saveEditedDraft] (chặn khi có bài đang đăng, vượt [ImageAltTextRules.MAX_CHARS]) rồi uỷ
     * quyền ghi, thu hồi duyệt và ghi lịch sử qua [DraftReviewRepository.updateImageAltText].
     * Bản nháp không có ảnh thì trả [DraftSaveResult.BlockedNoImage], trừ khi xoá alt text (`null`).
     */
    suspend fun saveImageAltText(draftId: String, altText: String?): DraftSaveResult
}

@Singleton
class RoomDraftEditorRepository @Inject constructor(
    private val draftDao: DraftDao,
    private val postDao: PostDao,
    private val draftReviewRepository: DraftReviewRepository,
) : DraftEditorRepository {

    override suspend fun getDraft(draftId: String): Draft? =
        draftDao.getById(draftId)?.toModel()

    override suspend fun hasActivePublishingPosts(draftId: String): Boolean =
        postDao.observeByDraft(draftId).first().any { post ->
            post.status == PostStatus.QUEUED || post.status == PostStatus.PUBLISHING
        }

    override suspend fun saveEditedDraft(draftId: String, newText: String): DraftSaveResult {
        return try {
            val freshEntity = draftDao.getById(draftId) ?: return DraftSaveResult.NotFound
            if (hasActivePublishingPosts(draftId)) {
                return DraftSaveResult.BlockedByActivePublish
            }
            if (newText.isBlank()) {
                return DraftSaveResult.BlockedBlankContent
            }
            if (DraftCharacterCounter.evaluate(newText, freshEntity.channel).isOverLimit) {
                return DraftSaveResult.BlockedOverLimit
            }
            draftReviewRepository.updateDraftContent(draftId, newText).toSaveResult()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            DraftSaveResult.StorageError(e)
        }
    }

    override suspend fun saveImageAltText(draftId: String, altText: String?): DraftSaveResult {
        return try {
            val freshEntity = draftDao.getById(draftId) ?: return DraftSaveResult.NotFound
            if (hasActivePublishingPosts(draftId)) {
                return DraftSaveResult.BlockedByActivePublish
            }
            // Không có ảnh thì không lưu alt text mới; vẫn cho xoá (null) để dọn alt text cũ còn sót.
            if (freshEntity.imageUri == null && ImageAltTextRules.normalize(altText) != null) {
                return DraftSaveResult.BlockedNoImage
            }
            if (ImageAltTextRules.isOverLimit(altText)) {
                return DraftSaveResult.BlockedOverLimit
            }
            draftReviewRepository.updateImageAltText(draftId, altText).toSaveResult()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            DraftSaveResult.StorageError(e)
        }
    }

    private fun DraftContentUpdateResult.toSaveResult(): DraftSaveResult = when (this) {
        is DraftContentUpdateResult.Updated -> DraftSaveResult.Saved(draft)
        is DraftContentUpdateResult.UpdatedWithoutHistory -> DraftSaveResult.SavedWithoutHistory(draft, cause)
        DraftContentUpdateResult.EmptyContent -> DraftSaveResult.BlockedBlankContent
        DraftContentUpdateResult.NotFound -> DraftSaveResult.NotFound
        is DraftContentUpdateResult.StorageError -> DraftSaveResult.StorageError(cause)
    }
}
