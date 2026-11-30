package com.lttbdd.socialagent.data.comments

import kotlinx.coroutines.CancellationException

/** Hẹn xử lý Room sau mỗi lượt sync, kể cả dữ liệu cũ còn chờ hoặc lượt sync chỉ thành công một phần. */
internal class ClassifyingCommentSync(
    private val delegate: CommentSync,
    private val scheduler: CommentClassificationScheduler,
) : CommentSync {
    override suspend fun sync(): CommentSyncResult = try {
        delegate.sync()
    } finally {
        try {
            scheduler.schedule()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Comment đã lưu vẫn hiển thị. Khởi động/lượt sync sau quét lại category null.
        }
    }
}
