package com.lttbdd.socialagent.data.comments

import androidx.room.withTransaction
import com.lttbdd.socialagent.core.ai.LlmClient
import com.lttbdd.socialagent.core.database.AppDatabase
import com.lttbdd.socialagent.core.database.dao.CommentDao
import com.lttbdd.socialagent.core.database.entity.CommentEntity
import com.lttbdd.socialagent.core.database.toModel
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Chỉ hỏi khả năng dùng cấu hình hiện có; không đưa key hoặc implementation AI vào hộp thư. */
internal fun interface CommentClassificationAvailability {
    suspend fun isAvailable(): Boolean
}

internal data class CommentClassificationResult(
    val classified: Int = 0,
    val failed: Int = 0,
    val deferred: Boolean = false,
)

internal fun interface CommentClassification {
    suspend fun classifyPending(): CommentClassificationResult
}

/** Room là hàng đợi bền vững: category null còn chờ, category hợp lệ đã hoàn tất. */
@Singleton
internal class CommentClassificationRepository @Inject constructor(
    private val database: AppDatabase,
    private val comments: CommentDao,
    private val llm: LlmClient,
    private val availability: CommentClassificationAvailability,
) : CommentClassification {
    private val classificationMutex = Mutex()

    override suspend fun classifyPending(): CommentClassificationResult = classificationMutex.withLock {
        val pending = comments.observe().first().filter { it.category == null }
            .sortedWith(compareBy<CommentEntity> { it.createdAtMillis }.thenBy { it.channel }.thenBy { it.id })
        var result = CommentClassificationResult()
        for (candidate in pending) {
            val current = find(candidate) ?: continue
            if (current.category != null) continue
            val ready = try {
                availability.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!ready) return@withLock result.copy(deferred = true)

            // Không giữ transaction Room trong lúc chờ mạng; một phản hồi AI lỗi không chặn bài còn lại.
            val category = try {
                llm.classifyComment(current.toModel())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                result = result.copy(failed = result.failed + 1)
                continue
            }
            val saved = database.withTransaction {
                val latest = find(current)
                if (latest == null || latest.category != null || latest.text != current.text ||
                    latest.createdAtMillis != current.createdAtMillis) {
                    false
                } else {
                    // Chỉ sửa category bằng khóa ghép; giữ trạng thái xử lý vừa được người dùng cập nhật.
                    comments.updateCategory(current.channel, current.id, category)
                    true
                }
            }
            result = if (saved) result.copy(classified = result.classified + 1) else result.copy(deferred = true)
        }
        result
    }

    private suspend fun find(comment: CommentEntity): CommentEntity? = comments
        .observe(channel = comment.channel, remotePostId = comment.remotePostId)
        .first().firstOrNull { it.id == comment.id }
}
