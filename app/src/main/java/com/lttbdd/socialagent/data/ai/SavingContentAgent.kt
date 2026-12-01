package com.lttbdd.socialagent.data.ai

import com.lttbdd.socialagent.core.ai.ContentAgent
import com.lttbdd.socialagent.core.model.AgentEvent
import com.lttbdd.socialagent.core.model.AgentStep
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.core.model.TopicBrief
import com.lttbdd.socialagent.data.review.DraftHistoryWriteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** Lưu bản nháp trước khi báo kênh hoàn tất, dùng chung cho lần sinh đầu và lần chạy lại. */
internal class SavingContentAgent(
    private val agent: ContentAgent,
    private val discardImage: suspend (String) -> Unit = {},
    private val save: suspend (Draft) -> Draft,
) : ContentAgent by agent {
    override fun generate(brief: TopicBrief): Flow<AgentEvent> = agent.generate(brief).saveResults()

    override fun regenerate(brief: TopicBrief, channel: ChannelType): Flow<AgentEvent> =
        agent.regenerate(brief, channel).saveResults()

    private fun Flow<AgentEvent>.saveResults(): Flow<AgentEvent> = flow {
        val images = PendingDraftImages(discardImage)
        try {
            // Context riêng theo lần collect, kế thừa qua channelFlow/các kênh và withContext(IO).
            this@saveResults.flowOn(images).collect { event ->
                val result = if (event is AgentEvent.ChannelDone) {
                    // Lưu DB và chuyển quyền sở hữu phải hoàn tất cùng nhau, kể cả khi caller vừa hủy.
                    withContext(NonCancellable) {
                        try {
                            val saved = save(event.draft)
                            images.committed(saved.imageUri)
                            AgentEvent.ChannelDone(saved)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (historyError: DraftHistoryWriteException) {
                            images.committed(historyError.savedDraft.imageUri)
                            AgentEvent.ChannelDone(historyError.savedDraft, historyWriteFailed = true)
                        } catch (_: Exception) {
                            AgentEvent.ChannelFailed(event.draft.channel, AgentStep.PACKAGE, ChannelFailureReason.DRAFT_SAVE_FAILED)
                        }
                    }
                } else event
                emit(result)
            }
        } finally {
            withContext(NonCancellable) { images.discardPending() }
        }
    }
}
