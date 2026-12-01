package com.lttbdd.socialagent.data.ai

import com.lttbdd.socialagent.core.ai.ContentAgent
import com.lttbdd.socialagent.core.model.AgentEvent
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.core.model.RewriteInstruction
import com.lttbdd.socialagent.core.model.TopicBrief
import kotlinx.coroutines.flow.Flow

/**
 * Decorator bọc [ContentAgent] để mọi lượt chạy [generate] và [regenerate] đều tự động ghi nhật ký
 * qua [AgentLogRecorder] (F2, Issue #31) mà không cần thay đổi hợp đồng trong `core/`.
 */
class LoggingContentAgent(
    private val delegate: ContentAgent,
    private val recorder: AgentLogRecorder,
) : ContentAgent {

    override fun generate(brief: TopicBrief): Flow<AgentEvent> =
        recorder.recordStream(brief, delegate.generate(brief))

    override fun regenerate(brief: TopicBrief, channel: ChannelType): Flow<AgentEvent> =
        recorder.recordStream(brief, delegate.regenerate(brief, channel))

    override suspend fun rewriteParagraph(
        draft: Draft,
        paragraph: String,
        instruction: RewriteInstruction,
    ): String = delegate.rewriteParagraph(draft, paragraph, instruction)

    override suspend fun regenerateImage(draft: Draft): String =
        delegate.regenerateImage(draft)
}
