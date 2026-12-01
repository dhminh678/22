package com.lttbdd.socialagent.di

import android.content.Context
import com.lttbdd.socialagent.core.ai.ContentAgent
import com.lttbdd.socialagent.core.ai.LlmClient
import com.lttbdd.socialagent.data.ai.AgentLogRecorder
import com.lttbdd.socialagent.data.ai.ApiKeySource
import com.lttbdd.socialagent.data.ai.ChannelImageRequest
import com.lttbdd.socialagent.data.ai.ContentAgentImpl
import com.lttbdd.socialagent.data.ai.DraftImageFiles
import com.lttbdd.socialagent.data.ai.DraftImages
import com.lttbdd.socialagent.data.ai.LlmConfigurationSource
import com.lttbdd.socialagent.data.ai.LoggingContentAgent
import com.lttbdd.socialagent.data.ai.ProviderImageApi
import com.lttbdd.socialagent.data.ai.SavingContentAgent
import com.lttbdd.socialagent.data.ai.llmChannelSubAgents
import com.lttbdd.socialagent.data.demo.DemoModeStore
import com.lttbdd.socialagent.data.review.DraftReviewRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object ContentAgentModule {
    @Provides
    @Singleton
    fun contentAgent(
        @ApplicationContext context: Context,
        drafts: DraftReviewRepository,
        llm: LlmClient,
        configurations: LlmConfigurationSource,
        keys: ApiKeySource,
        demoMode: DemoModeStore,
        logRecorder: AgentLogRecorder,
    ): ContentAgent {
        val http = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
        val files = DraftImageFiles(context)
        // Chế độ Demo (#73): phần chữ đã đi qua DemoAwareLlmClient; phần ảnh cũng không được gọi API có phí.
        val images = DraftImages(
            configurations,
            keys,
            ProviderImageApi(http),
            files,
            files,
            remoteAllowed = { !demoMode.isEnabled() },
        )
        val agent = ContentAgentImpl(
            subAgents = llmChannelSubAgents(llm, images),
            // regenerateImage dùng thân bài làm mô tả ảnh và nằm ngoài phiên lưu của SavingContentAgent:
            // bên gọi phải lưu Draft mới qua saveAgentDraft để ảnh cũ được dọn, nếu không ảnh mới sẽ mồ côi.
            createImage = { draft ->
                images.create(ChannelImageRequest(draft.topicId, draft.channel, draft.text, draft.text))
            },
        )
        val savingAgent = SavingContentAgent(agent, discardImage = files::discard) { draft ->
            drafts.saveAgentDraft(draft).getOrThrow()
        }
        return LoggingContentAgent(delegate = savingAgent, recorder = logRecorder)
    }
}
