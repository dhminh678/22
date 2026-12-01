package com.lttbdd.socialagent.data.ai

import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.TokenUsage

/**
 * Điểm nối bước Sinh ảnh ([com.lttbdd.socialagent.core.model.AgentStep.IMAGE]) của sub-agent với luồng sinh ảnh
 * theo kênh. Kích thước, phong cách ảnh và phương án dựng ảnh từ template thuộc Issue #28; sub-agent (#27) chỉ
 * cung cấp mô tả ảnh và nhận lại URI.
 *
 * Quy ước:
 * - Trả `null` khi không có cách sinh ảnh; bản nháp được đóng gói không kèm ảnh (F4 có nút sinh lại ảnh).
 * - Lỗi thì ném exception; orchestrator báo [com.lttbdd.socialagent.core.model.AgentEvent.ChannelFailed] ở bước IMAGE.
 * - Không bắt [kotlinx.coroutines.CancellationException].
 */
fun interface ChannelImageGenerator {
    suspend fun generate(request: ChannelImageRequest): GeneratedImage?

    companion object {
        /** Chưa có luồng sinh ảnh: không sinh ảnh, không tốn token. */
        val NONE = ChannelImageGenerator { null }
    }
}

/** Đầu vào sinh ảnh cho một kênh: [description] do bước Mô tả ảnh tạo, [postText] là bài đã qua bước Tự rà. */
data class ChannelImageRequest(
    val topicId: String,
    val channel: ChannelType,
    val description: String,
    val postText: String,
    val title: String = "",
)

/**
 * Ảnh đã sinh: [uri] để gắn vào bản nháp, [usage] là token/chi phí của bước sinh ảnh (nếu có).
 *
 * Alt text (Issue #64):
 * - [altText]: alt text có sẵn do nơi dựng ảnh biết chính xác nội dung ảnh (ví dụ chữ trên ảnh template).
 *   Khác `null` thì sub-agent dùng luôn, không gọi LLM.
 * - [fromDescription]: ảnh được vẽ theo mô tả của bước Mô tả ảnh. `false` (ảnh template) thì sub-agent không
 *   sinh alt text từ mô tả, vì mô tả không khớp với ảnh.
 */
data class GeneratedImage(
    val uri: String,
    val usage: TokenUsage = TokenUsage.ZERO,
    val altText: String? = null,
    val fromDescription: Boolean = true,
) {
    init {
        require(uri.isNotBlank()) { "URI ảnh không được rỗng" }
    }
}
