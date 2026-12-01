package com.lttbdd.socialagent.data.ai

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Sở hữu ảnh tạm của một lần collect; được truyền xuống cả sub-agent và tác vụ IO. */
internal class PendingDraftImages(
    private val discard: suspend (String) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PendingDraftImages>

    private val pending = mutableSetOf<String>()

    fun track(uri: String?) {
        if (uri != null) synchronized(pending) { pending.add(uri) }
    }

    /** Chỉ chuyển quyền sở hữu sang draft sau khi thao tác lưu đã hoàn tất. */
    fun committed(uri: String?) {
        if (uri != null) synchronized(pending) { pending.remove(uri) }
    }

    /** Caller chạy trong NonCancellable sau khi upstream đã dừng; không che lỗi/hủy gốc. */
    suspend fun discardPending() {
        val uris = synchronized(pending) { pending.toList().also { pending.clear() } }
        for (uri in uris) {
            try {
                discard(uri)
            } catch (_: Exception) {
                // Cleanup là best effort; vẫn thử các ảnh còn lại. Storage thật ghi log lỗi xóa.
            }
        }
    }
}
