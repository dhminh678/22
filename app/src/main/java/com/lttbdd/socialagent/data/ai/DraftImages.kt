package com.lttbdd.socialagent.data.ai

import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.LlmTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ChannelImage(
    val width: Int,
    val height: Int,
    val style: String,
    val openAiSize: String,
    val geminiRatio: String,
) {
    FACEBOOK(1200, 630, "Warm, approachable social editorial photography; energetic teal accents", "1536x1024", "16:9"),
    LINKEDIN(1200, 1200, "Professional editorial illustration with clean lines and deep navy accents", "1024x1024", "1:1");

    companion object {
        fun forChannel(channel: ChannelType): ChannelImage = when (channel) {
            ChannelType.FACEBOOK -> FACEBOOK
            ChannelType.LINKEDIN -> LINKEDIN
        }
    }
}

internal val ChannelImageRequest.layout: ChannelImage
    get() = ChannelImage.forChannel(channel)

internal fun ChannelImageRequest.prompt(): String = """
    Create one illustration for a ${channel.name} post.
    Style: ${layout.style}.
    Final crop: ${layout.width}x${layout.height}. Keep the main subject in the center with generous margins.
    Do not include text, logos, watermarks, or UI.
    Visual description:
    ${description.take(5000)}
""".trimIndent()

internal fun interface ImageApi {
    suspend fun generate(configuration: LlmModelConfiguration, key: String, request: ChannelImageRequest): ByteArray?
}

internal fun interface SaveGeneratedImage {
    suspend fun save(bytes: ByteArray, request: ChannelImageRequest): String?
}

internal fun interface RenderImageTemplate {
    suspend fun render(request: ChannelImageRequest): String?
}

/**
 * Sinh ảnh theo mô tả của từng kênh và dùng template offline khi API không trả về ảnh dùng được.
 *
 * [remoteAllowed] được đọc lại ở mỗi lần sinh ảnh. Khi trả `false` (chế độ Demo #73 đang bật) thì không đọc
 * cấu hình, không đọc key và không gọi API ảnh có tính phí, chỉ dựng ảnh từ template. Đọc trạng thái lỗi cũng
 * rơi về template, không gọi API.
 */
internal class DraftImages(
    private val configurations: LlmConfigurationSource,
    private val keys: ApiKeySource,
    private val api: ImageApi,
    private val generated: SaveGeneratedImage,
    private val template: RenderImageTemplate,
    private val timeoutMillis: Long = 90_000,
    private val remoteAllowed: suspend () -> Boolean = { true },
) : ChannelImageGenerator {
    /**
     * Ảnh từ API được vẽ theo mô tả ảnh nên sub-agent sinh alt text từ mô tả. Ảnh template chỉ có chữ, nên kèm
     * sẵn alt text là tiêu đề trên ảnh và đánh dấu không khớp mô tả (#64).
     */
    override suspend fun generate(request: ChannelImageRequest): GeneratedImage? {
        val remote = optionalImage { remoteImage(request) }
        val image = if (remote != null) {
            GeneratedImage(remote)
        } else {
            optionalImage { template.render(request) }?.let { uri ->
                GeneratedImage(
                    uri = uri,
                    altText = ImageAltText.fromTemplateTitle(request.templateTitle()),
                    fromDescription = false,
                )
            }
        }
        currentCoroutineContext()[PendingDraftImages]?.track(image?.uri)
        return image
    }

    suspend fun create(request: ChannelImageRequest): String? = generate(request)?.uri

    private suspend fun remoteImage(request: ChannelImageRequest): String? {
        if (!remoteAllowed()) return null
        val configuration = configurations.configurationFor(LlmTask.GENERATE_IMAGE) ?: return null
        val key = keys.keyFor(configuration.provider)?.takeIf { it.isNotBlank() } ?: return null
        val bytes = withTimeoutOrNull(timeoutMillis) { api.generate(configuration, key, request) } ?: return null
        return generated.save(bytes, request)
    }

    private suspend fun optionalImage(block: suspend () -> String?): String? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
