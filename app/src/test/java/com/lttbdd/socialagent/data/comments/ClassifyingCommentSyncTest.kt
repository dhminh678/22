package com.lttbdd.socialagent.data.comments

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lttbdd.socialagent.core.ai.LlmClient
import com.lttbdd.socialagent.core.database.AppDatabase
import com.lttbdd.socialagent.core.database.entity.CommentEntity
import com.lttbdd.socialagent.core.database.entity.PostEntity
import com.lttbdd.socialagent.core.model.ChannelAccount
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.ChatChunk
import com.lttbdd.socialagent.core.model.ChatRequest
import com.lttbdd.socialagent.core.model.Comment
import com.lttbdd.socialagent.core.model.CommentCategory
import com.lttbdd.socialagent.core.model.CommentStatus
import com.lttbdd.socialagent.core.model.ConnectionStatus
import com.lttbdd.socialagent.core.model.PostStatus
import com.lttbdd.socialagent.data.model.OAuthToken
import com.lttbdd.socialagent.data.social.RemoteCommentPage
import com.lttbdd.socialagent.di.CommentSyncModule
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ClassifyingCommentSyncTest {
    @Test
    fun bothChannelCommentsAreVisibleInRoomBeforeClassificationIsScheduled() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).build()
        try {
            var finishedSync = false
            var schedules = 0
            val delegate = CommentSync {
                db.commentDao().syncFromRemote(ChannelType.entries.map {
                    CommentEntity("same-id", it, "post", "Author", "content", 0, null, CommentStatus.NEW)
                })
                finishedSync = true
                CommentSyncResult()
            }
            // schedule() không suspend; dữ liệu trong Room được xác minh ngay sau lời gọi sync trả về.
            val sync = ClassifyingCommentSync(delegate, CommentClassificationScheduler {
                assertTrue(finishedSync)
                schedules++
            })
            assertEquals(CommentSyncResult(), sync.sync())
            assertEquals(1, schedules)
            val rows = db.commentDao().observe().first()
            assertEquals(2, rows.size)
            assertTrue(rows.all { it.category == null })
        } finally {
            db.close()
        }
    }

    @Test
    fun realSyncStoresBothChannelsThenQueuesClassificationAndResyncSkipsAi() = runTest {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).build()
        try {
            val fb = ChannelAccount(ChannelType.FACEBOOK, "123", "Page",
                ConnectionStatus.CONNECTED, emptySet())
            val li = fb.copy(type = ChannelType.LINKEDIN, accountId = "member")
            val accounts = object : CommentSyncAccounts {
                override suspend fun connected() = listOf(fb, li)
                override suspend fun <T> withToken(account: ChannelAccount,
                    action: suspend (OAuthToken) -> T): T = action(
                    OAuthToken(account.accountId, null,
                        scope = "r_member_social_feed", isFacebookProfile = false))
            }
            for ((channel, remoteId) in listOf(ChannelType.FACEBOOK to "123_1", ChannelType.LINKEDIN to "urn:li:share:2")) {
                db.postDao().insertIfAbsent(PostEntity(channel.name, null,
                    channel, PostStatus.PUBLISHED, UUID.randomUUID().toString(),
                    remoteId, null, null, 0, 0, 0))
            }
            val repository = CommentSyncRepository(db.postDao(), db.commentDao(), accounts,
                { channel, _ -> if (channel == ChannelType.FACEBOOK) fb.accountId else li.accountId },
            ) { channel, remoteId, _, _ ->
                RemoteCommentPage(listOf(
                    Comment("shared", channel, remoteId, "Author", "comment", 1)), null)
            }
            var schedules = 0
            val sync = CommentSyncModule.bindCommentSync(repository,
                CommentClassificationScheduler { schedules++ })
            assertEquals(CommentSyncResult(), sync.sync())
            assertEquals(1, schedules)
            assertEquals(2, db.commentDao().observe().first().count { it.category == null })
            var calls = 0
            val llm = object : LlmClient {
                override fun streamChat(request: ChatRequest) =
                    emptyFlow<ChatChunk>()
                override suspend fun draftReply(comment: Comment, postText: String) = "unused"
                override suspend fun classifyComment(comment: Comment): CommentCategory {
                    calls++
                    return if (comment.channel == ChannelType.FACEBOOK) CommentCategory.QUESTION
                        else CommentCategory.SPAM
                }
            }
            val classifier = CommentClassificationRepository(db, db.commentDao(), llm, CommentClassificationAvailability { true })
            assertEquals(2, classifier.classifyPending().classified)
            db.commentDao().updateStatus(ChannelType.FACEBOOK, "shared", CommentStatus.REPLIED)
            assertEquals(CommentSyncResult(), sync.sync())
            assertEquals(CommentClassificationResult(), classifier.classifyPending())
            assertEquals(2, calls)
            assertEquals(2, schedules)
            val rows = db.commentDao().observe().first().associateBy { it.channel }
            assertEquals(CommentCategory.QUESTION, rows.getValue(ChannelType.FACEBOOK).category)
            assertEquals(CommentStatus.REPLIED, rows.getValue(ChannelType.FACEBOOK).status)
            assertEquals(CommentCategory.SPAM, rows.getValue(ChannelType.LINKEDIN).category)
        } finally {
            db.close()
        }
    }

    @Test
    fun partialFailedEmptyAndRepeatedSyncsAllScheduleBacklogWithoutChangingResults() = runTest {
        val partial = CommentSyncResult(hasFailures = true, shouldRetry = true)
        var schedules = 0
        val scheduler = CommentClassificationScheduler { schedules++ }
        val sync = ClassifyingCommentSync(CommentSync { partial }, scheduler)
        repeat(2) { assertEquals(partial, sync.sync()) }
        assertEquals(CommentSyncResult(), ClassifyingCommentSync(CommentSync { CommentSyncResult() }, scheduler).sync())
        assertEquals(3, schedules)
        try {
            ClassifyingCommentSync(CommentSync { throw IOException("sync fixture") }, scheduler).sync()
            throw AssertionError("Expected failure")
        } catch (_: IOException) {
            assertEquals(4, schedules)
        }
    }

    @Test
    fun syncCancellationStillSchedulesSavedRowsAndPreservesCancellation() = runTest {
        val expected = CancellationException("cancel fixture")
        var scheduled = false
        val sync = ClassifyingCommentSync(CommentSync { throw expected }, CommentClassificationScheduler { scheduled = true })
        try {
            sync.sync()
            throw AssertionError("Cancellation swallowed")
        } catch (actual: CancellationException) {
            assertTrue(actual === expected)
            assertTrue(scheduled)
        }
    }

    @Test
    fun schedulerFailureDoesNotTurnSavedCommentsIntoASyncErrorOrMaskSyncCancellation() = runTest {
        val scheduler = CommentClassificationScheduler { throw IllegalStateException("work unavailable") }
        assertEquals(CommentSyncResult(), ClassifyingCommentSync(CommentSync { CommentSyncResult() }, scheduler).sync())
        val expected = CancellationException("cancel fixture")
        try {
            ClassifyingCommentSync(CommentSync { throw expected }, scheduler).sync()
            throw AssertionError("Cancellation swallowed")
        } catch (actual: CancellationException) {
            assertTrue(actual === expected)
        }
    }
}
