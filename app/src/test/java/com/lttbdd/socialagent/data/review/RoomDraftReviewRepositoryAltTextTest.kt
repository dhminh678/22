package com.lttbdd.socialagent.data.review

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lttbdd.socialagent.core.database.AppDatabase
import com.lttbdd.socialagent.core.database.dao.DraftDao
import com.lttbdd.socialagent.core.database.entity.DraftEntity
import com.lttbdd.socialagent.core.database.toEntity
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.core.model.PostStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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

/** Lưu alt text của ảnh qua [RoomDraftReviewRepository.updateImageAltText] (Issue #64). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RoomDraftReviewRepositoryAltTextTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var versionStore: FileDraftVersionStore
    private lateinit var repository: RoomDraftReviewRepository

    private val draft = Draft(
        id = "d-alt",
        topicId = "topic-alt",
        channel = ChannelType.LINKEDIN,
        text = "Bài về AI agents",
        imageUri = "content://images/1",
        imageAltText = "Robot đang viết",
        approved = false,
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
        repository = RoomDraftReviewRepository(db, db.draftDao(), versionStore)
    }

    @After
    fun tearDown() {
        if (db.isOpen) db.close()
    }

    @Test
    fun `luu alt text thi thu hoi duyet va ghi phien ban sua tay kem alt text`() = runTest {
        repository.saveAgentDraft(draft).getOrThrow()
        repository.approveDraft(draft.id, expectedText = draft.text)
        assertTrue(repository.requestPublish(draft.id) is PublishGateResult.ReadyToPublish)

        val result = repository.updateImageAltText(draft.id, "  Robot đang viết bên bàn gỗ  ")

        val saved = (result as DraftContentUpdateResult.Updated).draft
        assertEquals("Robot đang viết bên bàn gỗ", saved.imageAltText)
        assertEquals(draft.text, saved.text)
        assertEquals(draft.imageUri, saved.imageUri)
        assertFalse(saved.approved)
        assertTrue(repository.requestPublish(draft.id) is PublishGateResult.BlockedUnapproved)
        assertEquals("Robot đang viết bên bàn gỗ", db.draftDao().getById(draft.id)?.imageAltText)

        val versions = versionStore.getVersions(draft.id)
        assertEquals(
            listOf(DraftVersionSource.MANUAL_EDIT, DraftVersionSource.AI_GENERATED),
            versions.map { it.source },
        )
        assertEquals(listOf(draft.text, draft.text), versions.map { it.text })
        assertEquals(listOf("Robot đang viết bên bàn gỗ", "Robot đang viết"), versions.map { it.imageAltText })
    }

    @Test
    fun `xoa trang alt text thi luu null chu khong luu chuoi rong`() = runTest {
        repository.saveAgentDraft(draft).getOrThrow()

        val result = repository.updateImageAltText(draft.id, "   ")

        assertNull((result as DraftContentUpdateResult.Updated).draft.imageAltText)
        assertNull(db.draftDao().getById(draft.id)?.imageAltText)
        assertNull(versionStore.getVersions(draft.id).first().imageAltText)
    }

    @Test
    fun `alt text khong doi thi giu trang thai duyet va khong ghi lich su`() = runTest {
        repository.saveAgentDraft(draft).getOrThrow()
        repository.approveDraft(draft.id, expectedText = draft.text)

        val result = repository.updateImageAltText(draft.id, " ${draft.imageAltText} ")

        assertTrue((result as DraftContentUpdateResult.Updated).draft.approved)
        assertTrue(db.draftDao().getById(draft.id)?.approved == true)
        assertEquals(1, versionStore.getVersions(draft.id).size)
    }

    @Test
    fun `khong co ban nhap thi tra NotFound`() = runTest {
        assertEquals(DraftContentUpdateResult.NotFound, repository.updateImageAltText("khong-co", "Alt"))
    }

    @Test
    fun `ban nhap co tu truoc khi co lich su thi ghi ban goc kem alt text cu truoc`() = runTest {
        db.draftDao().upsert(draft.toEntity(updatedAtMillis = 1_000L))

        repository.updateImageAltText(draft.id, "Alt text mới")

        val versions = versionStore.getVersions(draft.id)
        assertEquals(
            listOf(DraftVersionSource.MANUAL_EDIT, DraftVersionSource.INITIAL),
            versions.map { it.source },
        )
        assertEquals(listOf("Alt text mới", "Robot đang viết"), versions.map { it.imageAltText })
        assertEquals(1_000L, versions.last().createdAtMillis)
    }

    @Test
    fun `loi ghi lich su van luu alt text va thu hoi duyet`() = runTest {
        val failingStore = object : DraftVersionStore by NoOpDraftVersionStore {
            override suspend fun recordVersion(
                draftId: String,
                text: String,
                source: DraftVersionSource,
                createdAtMillis: Long,
                imageAltText: String?,
            ): DraftVersion = throw java.io.IOException("Simulated disk full")
        }
        db.draftDao().upsert(draft.copy(approved = true).toEntity(updatedAtMillis = 1_000L))
        val repoWithFailingStore = RoomDraftReviewRepository(db, db.draftDao(), failingStore)

        val result = repoWithFailingStore.updateImageAltText(draft.id, "Alt text mới")

        assertTrue(result is DraftContentUpdateResult.UpdatedWithoutHistory)
        val stored = db.draftDao().getById(draft.id)
        assertEquals("Alt text mới", stored?.imageAltText)
        assertFalse(stored?.approved ?: true)
    }

    @Test
    fun `loi DB tra StorageError thay vi crash`() = runTest {
        val existing = draft.toEntity(updatedAtMillis = 1_000L)
        val failingDao = object : DraftDao() {
            override fun observeAll(): Flow<List<DraftEntity>> = emptyFlow()
            override fun observeByTopic(topicId: String): Flow<List<DraftEntity>> = emptyFlow()
            override suspend fun getById(id: String): DraftEntity? = existing.takeIf { id == it.id }
            override suspend fun upsert(draft: DraftEntity) {
                throw SQLiteException("Simulated storage full")
            }

            override suspend fun countPostsNotIn(draftId: String, finishedStatus: PostStatus): Int = 0
            override suspend fun deleteAbandonablePosts(
                draftId: String,
                finishedStatus: PostStatus,
                inFlightStatus: PostStatus,
            ): Int = 0

            override suspend fun deleteIfAllPostsIn(id: String, finishedStatus: PostStatus): Int = 0
            override suspend fun insert(draft: DraftEntity) = Unit
            override suspend fun update(draft: DraftEntity): Int = 0
            override suspend fun deleteByChannel(channel: ChannelType) {}
        }

        val result = RoomDraftReviewRepository(db, failingDao, versionStore)
            .updateImageAltText(draft.id, "Alt text mới")

        assertTrue((result as DraftContentUpdateResult.StorageError).cause is SQLiteException)
    }

    @Test
    fun `sua noi dung giu alt text va khoi phuc phien ban giu alt text cua anh hien tai`() = runTest {
        val versionRepository = DefaultDraftVersionRepository(
            database = db,
            draftDao = db.draftDao(),
            postDao = db.postDao(),
            draftVersionStore = versionStore,
        )
        repository.saveAgentDraft(draft).getOrThrow()
        val firstVersionId = versionStore.getVersions(draft.id).single().id
        repository.updateDraftContent(draft.id, "Bài đã sửa tay")
        repository.updateImageAltText(draft.id, "Alt text người dùng sửa")

        val restoreResult = versionRepository.restoreVersion(draft.id, firstVersionId)

        // Ảnh không đổi khi khôi phục nên alt text vẫn là alt text của ảnh hiện tại.
        val restored = (restoreResult as DraftRestoreResult.Restored).draft
        assertEquals(draft.text, restored.text)
        assertEquals("Alt text người dùng sửa", restored.imageAltText)
        val versions = versionStore.getVersions(draft.id)
        assertEquals(
            listOf(
                DraftVersionSource.RESTORED,
                DraftVersionSource.MANUAL_EDIT,
                DraftVersionSource.MANUAL_EDIT,
                DraftVersionSource.AI_GENERATED,
            ),
            versions.map { it.source },
        )
        assertEquals(
            listOf("Alt text người dùng sửa", "Alt text người dùng sửa", "Robot đang viết", "Robot đang viết"),
            versions.map { it.imageAltText },
        )
    }
}
