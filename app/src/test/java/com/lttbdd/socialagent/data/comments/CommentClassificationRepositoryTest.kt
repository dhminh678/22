package com.lttbdd.socialagent.data.comments

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lttbdd.socialagent.core.ai.LlmClient
import com.lttbdd.socialagent.core.database.AppDatabase
import com.lttbdd.socialagent.core.database.entity.CommentEntity
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.ChatChunk
import com.lttbdd.socialagent.core.model.ChatRequest
import com.lttbdd.socialagent.core.model.Comment
import com.lttbdd.socialagent.core.model.CommentCategory
import com.lttbdd.socialagent.core.model.CommentStatus
import com.lttbdd.socialagent.core.model.LlmProvider
import com.lttbdd.socialagent.data.ai.ApiKeySource
import com.lttbdd.socialagent.data.ai.LlmConfigurationSource
import com.lttbdd.socialagent.data.ai.LlmException
import com.lttbdd.socialagent.data.ai.LlmFailure
import com.lttbdd.socialagent.data.ai.LlmModelConfiguration
import com.lttbdd.socialagent.data.ai.ProviderAdapter
import com.lttbdd.socialagent.data.ai.RoutingLlmClient
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommentClassificationRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: AppDatabase
    private val facebook = ChannelType.FACEBOOK
    private val linkedin = ChannelType.LINKEDIN

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).build()
    }

    @After fun tearDown() = db.close()

    @Test
    fun classifiesAllFiveLabelsOnBothChannelsAndPreservesStatusesAndCompositeKeys() = runTest {
        val rows = ChannelType.entries.flatMap { channel -> CommentCategory.entries.mapIndexed { index, category ->
            row(category.name, channel, category.name, created = index.toLong(), status = CommentStatus.REPLIED)
        } }
        db.commentDao().upsertAll(rows)
        val llm = RecordingLlm { CommentCategory.valueOf(it.text) }
        assertEquals(CommentClassificationResult(classified = 10), repository(llm).classifyPending())
        assertEquals(10, llm.calls.size)
        val saved = db.commentDao().observe().first()
        for (item in saved) {
            assertEquals(CommentCategory.valueOf(item.text), item.category)
            assertEquals(CommentStatus.REPLIED, item.status)
        }
        assertEquals(setOf(facebook, linkedin), llm.calls.map { it.channel }.toSet())
    }

    @Test
    fun resyncAndRepeatedClassificationNeverCallAiForAlreadyLabeledComments() = runTest {
        val initial = row("same", facebook, "old", status = CommentStatus.IGNORED)
        db.commentDao().upsertAll(listOf(initial))
        val llm = RecordingLlm { CommentCategory.FEEDBACK }
        val classifier = repository(llm)
        assertEquals(1, classifier.classifyPending().classified)
        db.commentDao().syncFromRemote(listOf(initial.copy(text = "edited", category = null, status = CommentStatus.NEW)))
        assertEquals(CommentClassificationResult(), classifier.classifyPending())
        assertEquals(1, llm.calls.size)
        val saved = db.commentDao().observe().first().single()
        assertEquals(CommentCategory.FEEDBACK, saved.category)
        assertEquals(CommentStatus.IGNORED, saved.status)
        assertEquals("edited", saved.text)
    }

    @Test
    fun invalidResponseAndServiceFailureKeepCommentsVisibleAndOtherCommentsContinueThenRetryNextRun() = runTest {
        db.commentDao().upsertAll(listOf(row("bad", facebook, "bad"), row("network", linkedin, "network", 1), row("ok", linkedin, "ok", 2)))
        var failing = true
        val llm = RecordingLlm {
            if (failing && it.id == "bad") throw LlmException(LlmFailure.INVALID_RESPONSE)
            if (failing && it.id == "network") throw IOException("offline fixture")
            CommentCategory.PRAISE
        }
        val classifier = repository(llm)
        assertEquals(CommentClassificationResult(classified = 1, failed = 2), classifier.classifyPending())
        val saved = db.commentDao().observe().first().associateBy { it.id }
        assertEquals(3, saved.size)
        assertNull(saved.getValue("bad").category)
        assertNull(saved.getValue("network").category)
        assertEquals(CommentCategory.PRAISE, saved.getValue("ok").category)
        failing = false
        assertEquals(CommentClassificationResult(classified = 2), classifier.classifyPending())
        assertEquals(1, llm.calls.count { it.id == "ok" })
        assertTrue(db.commentDao().observe().first().all { it.category == CommentCategory.PRAISE })
    }

    @Test
    fun missingConfigurationMakesNoAiCallsAndNextRunAfterConfigurationClassifiesPendingRows() = runTest {
        db.commentDao().upsertAll(listOf(row("fb", facebook), row("li", linkedin)))
        var configured = false
        val llm = RecordingLlm { CommentCategory.QUESTION }
        val classifier = repository(llm, CommentClassificationAvailability { configured })
        assertEquals(CommentClassificationResult(deferred = true), classifier.classifyPending())
        assertTrue(llm.calls.isEmpty())
        assertEquals(2, db.commentDao().observe().first().count { it.category == null })
        configured = true
        assertEquals(2, classifier.classifyPending().classified)
    }

    @Test
    fun unavailableServiceMidRunStopsUntilNextRunWithoutDeletingPendingComments() = runTest {
        db.commentDao().upsertAll(listOf(row("first", facebook), row("second", linkedin, created = 1)))
        var available = true
        val llm = RecordingLlm { available = false; CommentCategory.SPAM }
        val result = repository(llm, CommentClassificationAvailability { available }).classifyPending()
        assertEquals(CommentClassificationResult(classified = 1, deferred = true), result)
        assertEquals(1, llm.calls.size)
        assertEquals(1, db.commentDao().observe().first().count { it.category == null })
    }

    @Test
    fun emptyAndAlreadyLabeledInboxDoNotReadConfigurationOrCallAi() = runTest {
        val llm = RecordingLlm { error("Must not classify") }
        val classifier = repository(llm, CommentClassificationAvailability { error("Must not read config") })
        assertEquals(CommentClassificationResult(), classifier.classifyPending())
        db.commentDao().upsertAll(listOf(row("labeled", facebook).copy(category = CommentCategory.PRAISE)))
        assertEquals(CommentClassificationResult(), classifier.classifyPending())
        assertTrue(llm.calls.isEmpty())
    }

    @Test
    fun userStatusAndCategoryChangesWhileAiIsRunningArePreserved() = runTest {
        db.commentDao().upsertAll(listOf(row("status", facebook), row("category", linkedin, created = 1)))
        val llm = RecordingLlm {
            if (it.id == "status") db.commentDao().updateStatus(it.channel, it.id, CommentStatus.REPLIED)
            else db.commentDao().updateCategory(it.channel, it.id, CommentCategory.FEEDBACK)
            CommentCategory.QUESTION
        }
        assertEquals(CommentClassificationResult(classified = 1, deferred = true), repository(llm).classifyPending())
        val saved = db.commentDao().observe().first().associateBy { it.id }
        assertEquals(CommentStatus.REPLIED, saved.getValue("status").status)
        assertEquals(CommentCategory.QUESTION, saved.getValue("status").category)
        assertEquals(CommentCategory.FEEDBACK, saved.getValue("category").category)
    }

    @Test
    fun changedOrDeletedCommentDoesNotReceiveAStaleLabelOrGetResurrected() = runTest {
        db.commentDao().upsertAll(listOf(row("edited", facebook), row("deleted", linkedin, created = 1)))
        val llm = RecordingLlm {
            if (it.id == "edited") db.commentDao().syncFromRemote(listOf(row(it.id, it.channel, "new content")))
            else db.commentDao().deleteByChannel(linkedin)
            CommentCategory.NEGATIVE
        }
        assertEquals(CommentClassificationResult(deferred = true), repository(llm).classifyPending())
        val saved = db.commentDao().observe().first().single()
        assertEquals("edited", saved.id)
        assertEquals("new content", saved.text)
        assertNull(saved.category)
    }

    @Test
    fun concurrentRunsOnlyClassifyTheSameCommentOnce() = runTest {
        db.commentDao().upsertAll(listOf(row("one", facebook)))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val llm = RecordingLlm { started.complete(Unit); release.await(); CommentCategory.SPAM }
        val classifier = repository(llm)
        val first = async { classifier.classifyPending() }
        started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { classifier.classifyPending() }
        assertEquals(1, llm.calls.size)
        release.complete(Unit)
        assertEquals(1, first.await().classified)
        assertEquals(CommentClassificationResult(), second.await())
        assertEquals(1, llm.calls.size)
    }

    @Test
    fun cancellationIsPropagatedAndPendingCommentCanBeProcessedLater() = runTest {
        db.commentDao().upsertAll(listOf(row("cancel", facebook)))
        val started = CompletableDeferred<Unit>()
        var block = true
        val llm = RecordingLlm {
            if (block) { started.complete(Unit); awaitCancellation() }
            CommentCategory.QUESTION
        }
        val classifier = repository(llm)
        val job = async { classifier.classifyPending() }
        started.await()
        job.cancelAndJoin()
        assertNull(db.commentDao().observe().first().single().category)
        block = false
        assertEquals(1, classifier.classifyPending().classified)
    }

    @Test
    fun categorySurvivesReopeningDatabaseAndInboxFlowUpdatesWithoutChangingFilter() = runTest {
        db.close()
        val file = File(temporary.root, "comments.db")
        fun open() = Room.databaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java, file.absolutePath).build()
        db = open()
        db.commentDao().upsertAll(listOf(row("persist", linkedin, status = CommentStatus.REPLIED)))
        val filter = CommentInboxFilter(channel = linkedin, status = CommentStatus.REPLIED)
        val inbox = CommentInboxRepository(db.commentDao())
        val update = async(start = CoroutineStart.UNDISPATCHED) {
            inbox.observeComments(filter, 10).first { it.singleOrNull()?.category == CommentCategory.FEEDBACK }
        }
        val llm = RecordingLlm { CommentCategory.FEEDBACK }
        assertEquals(1, repository(llm).classifyPending().classified)
        assertEquals(CommentStatus.REPLIED, update.await().single().status)
        db.close()
        db = open()
        val persisted = db.commentDao().observe().first().single()
        assertEquals(CommentCategory.FEEDBACK, persisted.category)
        assertEquals(CommentStatus.REPLIED, persisted.status)
        assertEquals(CommentClassificationResult(), repository(llm).classifyPending())
        assertEquals(1, llm.calls.size)
    }

    @Test
    fun realRouterInvalidJsonDoesNotSaveCategoryAndValidResponseOnNextCommentStillWorks() = runTest {
        db.commentDao().upsertAll(listOf(row("bad", facebook, "bad"), row("good", linkedin, "good", 1)))
        var calls = 0
        val adapter = object : ProviderAdapter {
            override val provider = LlmProvider.OPENAI
            override fun streamChat(request: ChatRequest, configuration: LlmModelConfiguration, apiKey: String) = flow {
                calls++
                emit(ChatChunk(if (calls == 1) """{"category":"OTHER"}""" else """{"category":"PRAISE"}"""))
            }
        }
        val router = RoutingLlmClient(LlmConfigurationSource { LlmModelConfiguration(LlmProvider.OPENAI, "fixture-model") },
            ApiKeySource { "fixture-key" }, setOf(adapter))
        assertEquals(CommentClassificationResult(classified = 1, failed = 1), repository(router).classifyPending())
        val rows = db.commentDao().observe().first().associateBy { it.id }
        assertNull(rows.getValue("bad").category)
        assertEquals(CommentCategory.PRAISE, rows.getValue("good").category)
        assertEquals(2, calls)
    }

    @Test
    fun realRouterMissingKeyOrConfigurationNeverCallsProviderAndLeavesBothChannelsUnclassified() = runTest {
        db.commentDao().upsertAll(listOf(row("fb", facebook), row("li", linkedin)))
        var calls = 0
        val adapter = object : ProviderAdapter {
            override val provider = LlmProvider.OPENAI
            override fun streamChat(request: ChatRequest, configuration: LlmModelConfiguration, apiKey: String) = flow<ChatChunk> {
                calls++; error("No provider request expected")
            }
        }
        for (hasConfiguration in listOf(false, true)) {
            val router = RoutingLlmClient(LlmConfigurationSource {
                if (hasConfiguration) LlmModelConfiguration(LlmProvider.OPENAI, "fixture-model") else null
            }, ApiKeySource { null }, setOf(adapter))
            assertEquals(CommentClassificationResult(failed = 2), repository(router).classifyPending())
        }
        assertEquals(0, calls)
        assertTrue(db.commentDao().observe().first().all { it.category == null })
    }

    private fun repository(llm: LlmClient, availability: CommentClassificationAvailability = CommentClassificationAvailability { true }) =
        CommentClassificationRepository(db, db.commentDao(), llm, availability)

    private fun row(id: String, channel: ChannelType, text: String = "comment", created: Long = 0,
        status: CommentStatus = CommentStatus.NEW) = CommentEntity(id, channel, "post", "Author", text, created, null, status)

    private class RecordingLlm(private val answer: suspend (Comment) -> CommentCategory) : LlmClient {
        val calls = mutableListOf<Comment>()
        override suspend fun classifyComment(comment: Comment): CommentCategory {
            calls += comment
            return answer(comment)
        }
        override fun streamChat(request: ChatRequest): Flow<ChatChunk> = emptyFlow()
        override suspend fun draftReply(comment: Comment, postText: String): String = error("Unused")
    }
}
