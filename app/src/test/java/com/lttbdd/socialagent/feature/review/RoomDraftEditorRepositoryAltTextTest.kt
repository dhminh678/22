package com.lttbdd.socialagent.feature.review

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lttbdd.socialagent.core.database.AppDatabase
import com.lttbdd.socialagent.core.database.entity.PostEntity
import com.lttbdd.socialagent.core.database.toEntity
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.core.model.PostStatus
import com.lttbdd.socialagent.data.review.DraftVersionSource
import com.lttbdd.socialagent.data.review.FileDraftVersionStore
import com.lttbdd.socialagent.data.review.ImageAltTextRules
import com.lttbdd.socialagent.data.review.RoomDraftReviewRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lưu alt text người dùng sửa ở màn xem trước qua [RoomDraftEditorRepository.saveImageAltText] (Issue #64). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RoomDraftEditorRepositoryAltTextTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var versionStore: FileDraftVersionStore
    private lateinit var repository: RoomDraftEditorRepository

    private val draft = Draft(
        id = "d-img",
        topicId = "topic-img",
        channel = ChannelType.FACEBOOK,
        text = "Bài có ảnh",
        imageUri = "content://images/1",
        imageAltText = "Robot đang viết",
        approved = true,
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        versionStore = FileDraftVersionStore(
            baseDir = tempFolder.newFolder("draft_versions"),
            ioDispatcher = Dispatchers.Unconfined,
        )
        repository = RoomDraftEditorRepository(
            draftDao = db.draftDao(),
            postDao = db.postDao(),
            draftReviewRepository = RoomDraftReviewRepository(db, db.draftDao(), versionStore),
        )
    }

    @After
    fun tearDown() {
        if (db.isOpen) db.close()
    }

    @Test
    fun `luu alt text thi thu hoi duyet va ghi lich su`() = runTest {
        db.draftDao().upsert(draft.toEntity(updatedAtMillis = 1_000L))

        val result = repository.saveImageAltText(draft.id, "Robot đang viết bên bàn gỗ")

        val saved = (result as DraftSaveResult.Saved).draft
        assertEquals("Robot đang viết bên bàn gỗ", saved.imageAltText)
        assertFalse(saved.approved)
        assertEquals(draft.text, saved.text)
        val latest = versionStore.getVersions(draft.id).first()
        assertEquals(DraftVersionSource.MANUAL_EDIT, latest.source)
        assertEquals("Robot đang viết bên bàn gỗ", latest.imageAltText)
    }

    @Test
    fun `de trong thi luu null`() = runTest {
        db.draftDao().upsert(draft.toEntity(updatedAtMillis = 1_000L))

        val result = repository.saveImageAltText(draft.id, "  ")

        assertNull((result as DraftSaveResult.Saved).draft.imageAltText)
        assertNull(repository.getDraft(draft.id)?.imageAltText)
    }

    @Test
    fun `bi chan khi ban nhap co bai QUEUED hoac PUBLISHING`() = runTest {
        listOf(PostStatus.QUEUED, PostStatus.PUBLISHING).forEachIndexed { index, status ->
            val draftId = "d-pub-$index"
            db.draftDao().upsert(draft.copy(id = draftId, topicId = "topic-$index").toEntity(updatedAtMillis = 1_000L))
            db.postDao().insertIfAbsent(post(draftId, status))

            val result = repository.saveImageAltText(draftId, "Sửa khi đang đăng")

            assertEquals(DraftSaveResult.BlockedByActivePublish, result)
            val stored = repository.getDraft(draftId)
            assertEquals("Robot đang viết", stored?.imageAltText)
            assertTrue(stored?.approved == true)
        }
    }

    @Test
    fun `vuot 250 ky tu thi bi chan va khong ghi DB`() = runTest {
        db.draftDao().upsert(draft.toEntity(updatedAtMillis = 1_000L))

        val tooLong = "a".repeat(ImageAltTextRules.MAX_CHARS + 1)
        assertEquals(DraftSaveResult.BlockedOverLimit, repository.saveImageAltText(draft.id, tooLong))
        assertEquals("Robot đang viết", repository.getDraft(draft.id)?.imageAltText)

        val atLimit = "a".repeat(ImageAltTextRules.MAX_CHARS)
        assertTrue(repository.saveImageAltText(draft.id, atLimit) is DraftSaveResult.Saved)
    }

    @Test
    fun `ban nhap khong co anh thi khong luu alt text moi va giu nguyen trang thai duyet`() = runTest {
        val noImage = draft.copy(imageUri = null, imageAltText = null)
        db.draftDao().upsert(noImage.toEntity(updatedAtMillis = 1_000L))

        assertEquals(DraftSaveResult.BlockedNoImage, repository.saveImageAltText(noImage.id, "Alt text mới"))

        val stored = repository.getDraft(noImage.id)
        assertNull(stored?.imageAltText)
        assertTrue(stored?.approved == true)
        assertTrue(versionStore.getVersions(noImage.id).isEmpty())
    }

    @Test
    fun `ban nhap khong co anh van xoa duoc alt text cu con sot`() = runTest {
        val staleAltText = draft.copy(imageUri = null, imageAltText = "Alt text của ảnh cũ")
        db.draftDao().upsert(staleAltText.toEntity(updatedAtMillis = 1_000L))

        val result = repository.saveImageAltText(staleAltText.id, "   ")

        assertNull((result as DraftSaveResult.Saved).draft.imageAltText)
        assertNull(repository.getDraft(staleAltText.id)?.imageAltText)
    }

    @Test
    fun `khong co ban nhap thi tra NotFound`() = runTest {
        assertEquals(DraftSaveResult.NotFound, repository.saveImageAltText("khong-co", "Alt"))
    }

    private fun post(draftId: String, status: PostStatus) = PostEntity(
        id = "post-$draftId",
        draftId = draftId,
        channel = ChannelType.FACEBOOK,
        status = status,
        idempotencyKey = "idem-$draftId",
        remotePostId = null,
        url = null,
        errorMessage = null,
        attemptCount = 0,
        createdAtMillis = 1_000L,
        updatedAtMillis = 1_000L,
    )
}
