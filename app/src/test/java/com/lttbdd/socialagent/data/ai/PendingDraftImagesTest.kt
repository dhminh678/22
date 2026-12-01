package com.lttbdd.socialagent.data.ai

import com.lttbdd.socialagent.core.ai.LlmClient
import com.lttbdd.socialagent.core.model.AgentEvent
import com.lttbdd.socialagent.core.model.AgentStep
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.ChatChunk
import com.lttbdd.socialagent.core.model.ChatRequest
import com.lttbdd.socialagent.core.model.Comment
import com.lttbdd.socialagent.core.model.CommentCategory
import com.lttbdd.socialagent.core.model.ContentLanguage
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.core.model.LlmProvider
import com.lttbdd.socialagent.core.model.TopicBrief
import com.lttbdd.socialagent.data.review.DraftHistoryWriteException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingDraftImagesTest {
    private val channel = ChannelType.FACEBOOK
    private val configuration = LlmModelConfiguration(LlmProvider.OPENAI, "fixture-model")
    private val writer = object : LlmClient {
        override fun streamChat(request: ChatRequest) = flowOf(ChatChunk("Bài viết tiếng Việt"))
        override suspend fun classifyComment(comment: Comment): CommentCategory = error("Unexpected")
        override suspend fun draftReply(comment: Comment, postText: String): String = error("Unexpected")
    }

    @Test
    fun cancellationAfterApiOrTemplateCreatesImageButBeforeChannelDoneDiscardsIt() = runTest {
        for (useApi in listOf(true, false)) {
            val stored = mutableSetOf<String>()
            val uri = "content://temporary/${if (useApi) "api" else "template"}"
            val images = images(useApi, stored, uri)
            val imageFinished = CompletableDeferred<Unit>()
            val original = llmChannelSubAgents(writer, images).getValue(channel)
            val paused = ChannelSubAgent { context, emit ->
                original.run(context) { event ->
                    if (event is AgentEvent.StepFinished && event.step == AgentStep.IMAGE) {
                        imageFinished.complete(Unit)
                        awaitCancellation()
                    }
                    emit(event)
                }
            }
            val saved = mutableListOf<Draft>()
            val discarded = mutableListOf<String>()
            val agent = SavingContentAgent(ContentAgentImpl(mapOf(channel to paused)), discardImage = {
                discarded += it
                stored.remove(it)
            }) { it.also { saved += it } }
            val events = mutableListOf<AgentEvent>()
            val job = launch { agent.generate(brief()).collect { events += it } }
            imageFinished.await()
            assertEquals(setOf(uri), stored)

            job.cancelAndJoin()

            assertTrue(job.isCancelled)
            assertEquals(listOf(uri), discarded)
            assertTrue(stored.isEmpty())
            assertTrue(saved.isEmpty())
            assertTrue(events.none { it is AgentEvent.ChannelDone })
        }
    }

    @Test
    fun bufferedChannelDoneNotConsumedBySavingLayerStillOwnsTemporaryImage() = runTest {
        val stored = mutableSetOf<String>()
        val images = images(true, stored, "content://temporary/buffered")
        val sent = CompletableDeferred<Unit>()
        val collectorStarted = CompletableDeferred<Unit>()
        val original = llmChannelSubAgents(writer, images).getValue(channel)
        val subAgent = ChannelSubAgent { context, emit ->
            original.run(context) { event ->
                emit(event)
                if (event is AgentEvent.ChannelDone) sent.complete(Unit)
            }
        }
        var saves = 0
        val agent = SavingContentAgent(ContentAgentImpl(mapOf(channel to subAgent)), discardImage = { stored.remove(it) }) {
            saves++
            it
        }
        val job = launch {
            agent.generate(brief()).collect {
                if (it is AgentEvent.BriefReady) { collectorStarted.complete(Unit); awaitCancellation() }
            }
        }
        collectorStarted.await()
        sent.await()
        assertFalse(stored.isEmpty())

        job.cancelAndJoin()

        assertTrue(stored.isEmpty())
        assertEquals(0, saves)
    }

    @Test
    fun committedImageSurvivesCancellationBeforeChannelDoneReachesUi() = runTest {
        val stored = mutableSetOf<String>()
        val images = images(true, stored, "content://temporary/committed")
        val saving = CompletableDeferred<Unit>()
        val finishSave = CompletableDeferred<Unit>()
        val saved = mutableListOf<Draft>()
        val agent = SavingContentAgent(ContentAgentImpl(llmChannelSubAgents(writer, images)), discardImage = { stored.remove(it) }) {
            saving.complete(Unit)
            finishSave.await()
            it.also { draft -> saved += draft }
        }
        val delivered = mutableListOf<AgentEvent>()
        val job = launch { agent.generate(brief()).collect { delivered += it } }
        saving.await()

        job.cancel()
        runCurrent()
        finishSave.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, saved.size)
        assertEquals(setOf(saved.single().imageUri), stored)
        assertTrue(delivered.none { it is AgentEvent.ChannelDone })
    }

    @Test
    fun saveFailureDiscardsImageButCommittedDraftWithHistoryFailureKeepsIt() = runTest {
        for (historyCommitted in listOf(false, true)) {
            val stored = mutableSetOf<String>()
            val images = images(false, stored, "content://temporary/template")
            val agent = SavingContentAgent(ContentAgentImpl(llmChannelSubAgents(writer, images)), discardImage = { stored.remove(it) }) {
                if (historyCommitted) throw DraftHistoryWriteException(it, IOException("History fixture"))
                throw IOException("Save fixture")
            }

            val events = agent.generate(brief()).toList()

            if (historyCommitted) {
                assertTrue(events.filterIsInstance<AgentEvent.ChannelDone>().single().historyWriteFailed)
                assertEquals(setOf("content://temporary/template"), stored)
            } else {
                assertEquals(ChannelFailureReason.DRAFT_SAVE_FAILED,
                    events.filterIsInstance<AgentEvent.ChannelFailed>().single().reason)
                assertTrue(stored.isEmpty())
            }
        }
    }

    @Test
    fun concurrentCollectionsDoNotDiscardEachOthersCommittedImages() = runTest {
        val stored = mutableSetOf<String>()
        val images = images(true, stored, null)
        val pause = CompletableDeferred<Unit>()
        val original = llmChannelSubAgents(writer, images).getValue(channel)
        val subAgent = ChannelSubAgent { context, emit ->
            original.run(context) { event ->
                if (context.brief.id == "cancel" && event is AgentEvent.StepFinished && event.step == AgentStep.IMAGE) {
                    pause.complete(Unit)
                    awaitCancellation()
                }
                emit(event)
            }
        }
        val agent = SavingContentAgent(ContentAgentImpl(mapOf(channel to subAgent)), discardImage = { stored.remove(it) }) { it }
        val cancelled = launch { agent.generate(brief("cancel")).collect() }
        pause.await()
        val completed = agent.regenerate(brief("keep"), channel).toList()
        cancelled.cancelAndJoin()

        assertEquals(1, completed.filterIsInstance<AgentEvent.ChannelDone>().size)
        assertEquals(setOf("content://temporary/keep"), stored)
    }

    private fun images(api: Boolean, stored: MutableSet<String>, uri: String?) = DraftImages(
        LlmConfigurationSource { if (api) configuration else null },
        ApiKeySource { "fixture-key" },
        ImageApi { _, _, _ -> byteArrayOf(1) },
        SaveGeneratedImage { _, request -> (uri ?: "content://temporary/${request.topicId}").also { stored += it } },
        RenderImageTemplate { request -> (uri ?: "content://temporary/${request.topicId}").also { stored += it } },
    )

    private fun brief(id: String = "topic") = TopicBrief(
        id, "Bài mới", "Chia sẻ", "Bạn đọc", "Thân thiện", ContentLanguage.VI, setOf(channel),
    )
}
