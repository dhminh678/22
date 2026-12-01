package com.lttbdd.socialagent.feature.review

import androidx.lifecycle.SavedStateHandle
import com.lttbdd.socialagent.R
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.data.review.ImageAltTextRules
import com.lttbdd.socialagent.data.review.PrePublishWarningType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftPreviewViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeRepository: FakeDraftEditorRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeRepository = FakeDraftEditorRepository(
            initialDrafts = listOf(
                Draft(
                    id = "draft-fb",
                    topicId = "topic-1",
                    channel = ChannelType.FACEBOOK,
                    text = "Bài nháp ban đầu cho Facebook",
                    approved = true,
                ),
                Draft(
                    id = "draft-img",
                    topicId = "topic-2",
                    channel = ChannelType.LINKEDIN,
                    text = "Bài có ảnh minh hoạ",
                    imageUri = "content://images/1",
                    imageAltText = SAVED_ALT_TEXT,
                    approved = true,
                ),
                Draft(
                    id = "draft-img-no-alt",
                    topicId = "topic-3",
                    channel = ChannelType.FACEBOOK,
                    text = "Bài có ảnh nhưng chưa có alt text",
                    imageUri = "content://images/2",
                    imageAltText = null,
                    approved = false,
                ),
            ),
        )
    }

    private fun viewModelFor(draftId: String, handle: SavedStateHandle = handleFor(draftId)) =
        DraftPreviewViewModel(fakeRepository, handle)

    private fun handleFor(draftId: String) = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to draftId))

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `missing or unknown draftId sets isDraftNotFound true`() = runTest {
        val noArgVm = DraftPreviewViewModel(fakeRepository, SavedStateHandle())
        advanceUntilIdle()
        assertTrue(noArgVm.uiState.value.isDraftNotFound)
        assertNull(noArgVm.uiState.value.draft)

        val unknownVm = DraftPreviewViewModel(
            fakeRepository,
            SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "unknown-id")),
        )
        advanceUntilIdle()
        assertTrue(unknownVm.uiState.value.isDraftNotFound)
    }

    @Test
    fun `switching preview channel does not change draft channel or block valid Facebook save`() = runTest {
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val viewModel = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()

        val longFacebookText = "a".repeat(3_500)
        viewModel.onTextChanged(longFacebookText)
        viewModel.onChannelPreviewSelected(ChannelType.LINKEDIN)

        val previewState = viewModel.uiState.value
        assertEquals(ChannelType.LINKEDIN, previewState.selectedChannel)
        // Bộ đếm xem trước theo LinkedIn báo vượt 500 ký tự
        assertTrue(previewState.characterCount.isOverLimit)
        assertEquals(500, previewState.characterCount.excessChars)
        // Nhưng vẫn cho phép lưu vì kênh thật của bản nháp là FACEBOOK (giới hạn 63.206)
        assertTrue(previewState.canSave)
        assertNull(previewState.textErrorRes)

        viewModel.onSaveClicked()
        advanceUntilIdle()

        val savedState = viewModel.uiState.value
        assertEquals(ChannelType.FACEBOOK, savedState.draft?.channel)
        assertEquals(longFacebookText, savedState.draft?.text)
        assertFalse(savedState.draft?.approved ?: true)
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_save_success),
            viewModel.events.first(),
        )
    }

    @Test
    fun `manual edit, reset, and save update state and revoke approval`() = runTest {
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val viewModel = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()

        viewModel.onTextChanged("Nội dung sửa tay")
        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
        assertTrue(viewModel.uiState.value.canSave)

        viewModel.onResetEdits()
        assertEquals("Bài nháp ban đầu cho Facebook", viewModel.uiState.value.editedText)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)

        viewModel.onTextChanged("Nội dung cuối cùng")
        viewModel.onSaveClicked()
        advanceUntilIdle()

        val savedState = viewModel.uiState.value
        assertFalse(savedState.hasUnsavedChanges)
        assertEquals("Nội dung cuối cùng", savedState.draft?.text)
        assertFalse(savedState.draft?.approved ?: true)
    }

    @Test
    fun `storage failure during save emits preview_save_failed without crashing`() = runTest {
        fakeRepository.failNextSaveWithStorageError = true
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val viewModel = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()

        viewModel.onTextChanged("Nội dung mới")
        viewModel.onSaveClicked()
        advanceUntilIdle()

        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_save_failed),
            viewModel.events.first(),
        )
    }

    @Test
    fun `history failure during save still updates draft and emits preview_save_success_without_history`() = runTest {
        fakeRepository.failNextSaveHistoryOnly = true
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val viewModel = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()

        viewModel.onTextChanged("Nội dung đã sửa nhưng lỗi lịch sử")
        viewModel.onSaveClicked()
        advanceUntilIdle()

        assertEquals("Nội dung đã sửa nhưng lỗi lịch sử", viewModel.uiState.value.draft?.text)
        assertFalse(viewModel.uiState.value.draft?.approved ?: true)
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_save_success_without_history),
            viewModel.events.first(),
        )
    }

    @Test
    fun `draft with active publishing post locks editing`() = runTest {
        fakeRepository.activePublishingDraftIds.add("draft-fb")
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val viewModel = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isEditingLockedByPublishing)
        assertFalse(state.canSave)

        viewModel.onTextChanged("Thử sửa khi đang khóa")
        assertEquals("Bài nháp ban đầu cho Facebook", viewModel.uiState.value.editedText)
    }

    @Test
    fun `SavedStateHandle restores normal text but skips oversized text to avoid TransactionTooLargeException`() = runTest {
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val firstVm = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()

        firstVm.onTextChanged("Chưa kịp lưu")
        firstVm.onChannelPreviewSelected(ChannelType.LINKEDIN)

        val restoredVm = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()
        assertEquals("Chưa kịp lưu", restoredVm.uiState.value.editedText)
        assertEquals(ChannelType.LINKEDIN, restoredVm.uiState.value.selectedChannel)

        // Nội dung vượt ngưỡng MAX_SAVED_STATE_CHARS không bị đẩy vào SavedStateHandle
        val hugeText = "x".repeat(DraftPreviewViewModel.MAX_SAVED_STATE_CHARS + 500)
        restoredVm.onTextChanged(hugeText)
        val afterProcessDeathVm = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()
        assertEquals("Bài nháp ban đầu cho Facebook", afterProcessDeathVm.uiState.value.editedText)
    }

    @Test
    fun `prePublishWarnings updates in real time as user edits draft text`() = runTest {
        val handle = SavedStateHandle(mapOf(DraftPreviewViewModel.ARG_DRAFT_ID to "draft-fb"))
        val viewModel = DraftPreviewViewModel(fakeRepository, handle)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.prePublishWarnings.isEmpty())

        viewModel.onTextChanged("Tăng 60% lượt xem, nhắn 0912345678")
        assertEquals(
            setOf(PrePublishWarningType.PERSONAL_INFO, PrePublishWarningType.UNSOURCED_STATISTIC),
            viewModel.uiState.value.prePublishWarnings.map { it.type }.toSet(),
        )

        viewModel.onTextChanged("Theo báo cáo Q3, lượt xem tăng 60%.")
        assertTrue(viewModel.uiState.value.prePublishWarnings.isEmpty())
    }

    // ---- Alt text cho ảnh (Issue #64) ----

    @Test
    fun `draft without image hides alt text section and never has unsaved alt text`() = runTest {
        val viewModel = viewModelFor("draft-fb")
        advanceUntilIdle()

        viewModel.onAltTextChanged("Alt text cho bài không có ảnh")

        val state = viewModel.uiState.value
        assertFalse(state.hasImage)
        assertFalse(state.isAltTextMissing)
        assertFalse(state.hasUnsavedAltTextChanges)
        assertFalse(state.canSaveAltText)
    }

    @Test
    fun `draft with image shows saved alt text, counter and missing state`() = runTest {
        val withAlt = viewModelFor("draft-img")
        val withoutAlt = viewModelFor("draft-img-no-alt")
        advanceUntilIdle()

        val state = withAlt.uiState.value
        assertTrue(state.hasImage)
        assertFalse(state.isAltTextMissing)
        assertEquals(SAVED_ALT_TEXT, state.editedAltText)
        assertEquals(SAVED_ALT_TEXT.length, state.altTextCount.currentLength)
        assertEquals(250, state.altTextCount.maxChars)
        assertFalse(state.hasUnsavedAltTextChanges)
        assertFalse(state.canSaveAltText)
        assertNull(state.altTextErrorRes)

        val missing = withoutAlt.uiState.value
        assertTrue(missing.hasImage)
        assertTrue(missing.isAltTextMissing)
        assertEquals("", missing.editedAltText)
    }

    @Test
    fun `saving alt text revokes approval and keeps unsaved post edits`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        viewModel.onTextChanged("Nội dung bài đang sửa dở")
        viewModel.onAltTextChanged("Robot gõ phím bên cửa sổ")
        assertTrue(viewModel.uiState.value.hasUnsavedAltTextChanges)
        assertTrue(viewModel.uiState.value.canSaveAltText)

        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf<String?>("Robot gõ phím bên cửa sổ"), fakeRepository.savedAltTexts)
        assertEquals("Robot gõ phím bên cửa sổ", state.draft?.imageAltText)
        assertFalse(state.draft?.approved ?: true)
        assertFalse(state.hasUnsavedAltTextChanges)
        // Nội dung bài chưa lưu vẫn được giữ, không bị ghi đè bởi lần lưu alt text.
        assertEquals("Bài có ảnh minh hoạ", state.draft?.text)
        assertEquals("Nội dung bài đang sửa dở", state.editedText)
        assertTrue(state.hasUnsavedChanges)
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_alt_text_save_success),
            viewModel.events.first(),
        )
    }

    @Test
    fun `clearing alt text saves null instead of empty string`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        viewModel.onAltTextChanged("   ")
        assertTrue(viewModel.uiState.value.canSaveAltText)
        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()

        assertEquals(listOf<String?>(null), fakeRepository.savedAltTexts)
        val state = viewModel.uiState.value
        assertNull(state.draft?.imageAltText)
        assertTrue(state.isAltTextMissing)
        assertEquals("", state.editedAltText)
    }

    @Test
    fun `extra whitespace around alt text is not an unsaved change`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        viewModel.onAltTextChanged("  $SAVED_ALT_TEXT \n")

        assertFalse(viewModel.uiState.value.hasUnsavedAltTextChanges)
        assertFalse(viewModel.uiState.value.canSaveAltText)
    }

    @Test
    fun `alt text over limit shows error and is not saved`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        viewModel.onAltTextChanged("a".repeat(250))
        assertNull(viewModel.uiState.value.altTextErrorRes)
        assertTrue(viewModel.uiState.value.canSaveAltText)

        viewModel.onAltTextChanged("a".repeat(251))
        val state = viewModel.uiState.value
        assertTrue(state.altTextCount.isOverLimit)
        assertEquals(R.string.preview_alt_text_error_over_limit, state.altTextErrorRes)
        assertFalse(state.canSaveAltText)

        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        assertTrue(fakeRepository.savedAltTexts.isEmpty())
        assertEquals(SAVED_ALT_TEXT, viewModel.uiState.value.draft?.imageAltText)
    }

    @Test
    fun `active publishing post locks alt text editing and saving`() = runTest {
        fakeRepository.activePublishingDraftIds.add("draft-img")
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        viewModel.onAltTextChanged("Sửa khi đang khoá")
        assertEquals(SAVED_ALT_TEXT, viewModel.uiState.value.editedAltText)
        assertFalse(viewModel.uiState.value.canSaveAltText)

        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        assertTrue(fakeRepository.savedAltTexts.isEmpty())
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_publishing_locked_warning),
            viewModel.events.first(),
        )
    }

    @Test
    fun `post queued after opening the screen blocks alt text save and locks editing`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()
        viewModel.onAltTextChanged("Alt text mới")
        fakeRepository.activePublishingDraftIds.add("draft-img")

        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isEditingLockedByPublishing)
        assertFalse(state.canSaveAltText)
        assertEquals(SAVED_ALT_TEXT, state.draft?.imageAltText)
        assertTrue(state.draft?.approved ?: false)
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_publishing_locked_warning),
            viewModel.events.first(),
        )
    }

    @Test
    fun `alt text save results without history or with storage error emit matching messages`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        fakeRepository.failNextAltTextSaveWithStorageError = true
        viewModel.onAltTextChanged("Alt text lỗi lưu")
        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_alt_text_save_failed),
            viewModel.events.first(),
        )
        assertTrue(viewModel.uiState.value.hasUnsavedAltTextChanges)

        fakeRepository.failNextSaveHistoryOnly = true
        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_alt_text_save_success_without_history),
            viewModel.events.first(),
        )
        assertEquals("Alt text lỗi lưu", viewModel.uiState.value.draft?.imageAltText)
    }

    @Test
    fun `alt text save blocked because draft has no image shows failure and keeps the edit`() = runTest {
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()

        fakeRepository.blockNextAltTextSaveNoImage = true
        viewModel.onAltTextChanged("Ảnh vừa bị gỡ")
        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()

        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_alt_text_save_failed),
            viewModel.events.first(),
        )
        assertTrue(fakeRepository.savedAltTexts.isEmpty())
        assertEquals("Ảnh vừa bị gỡ", viewModel.uiState.value.editedAltText)
        assertTrue(viewModel.uiState.value.hasUnsavedAltTextChanges)
    }

    @Test
    fun `tapping save alt text again while the first save is running saves only once`() = runTest {
        val gate = CompletableDeferred<Unit>()
        fakeRepository.altTextSaveGate = gate
        val viewModel = viewModelFor("draft-img")
        advanceUntilIdle()
        viewModel.onAltTextChanged("Robot gõ phím")

        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        // Lần lưu đầu đang chờ: bấm thêm lần nữa thì bị bỏ qua.
        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        assertEquals(1, fakeRepository.altTextSaveCalls)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, fakeRepository.altTextSaveCalls)
        assertEquals(listOf<String?>("Robot gõ phím"), fakeRepository.savedAltTexts)
        assertEquals(
            DraftPreviewEvent.ShowMessage(R.string.preview_alt_text_save_success),
            viewModel.events.first(),
        )

        // Lưu xong thì lần sửa tiếp theo lưu được bình thường.
        viewModel.onAltTextChanged("Robot gõ phím bên cửa sổ")
        viewModel.onSaveAltTextClicked()
        advanceUntilIdle()
        assertEquals(2, fakeRepository.altTextSaveCalls)
        assertEquals("Robot gõ phím bên cửa sổ", viewModel.uiState.value.draft?.imageAltText)
    }

    @Test
    fun `SavedStateHandle restores unsaved alt text`() = runTest {
        val handle = handleFor("draft-img")
        val firstVm = viewModelFor("draft-img", handle)
        advanceUntilIdle()
        firstVm.onAltTextChanged("Alt text chưa kịp lưu")

        val restoredVm = viewModelFor("draft-img", handle)
        advanceUntilIdle()

        assertEquals("Alt text chưa kịp lưu", restoredVm.uiState.value.editedAltText)
        assertTrue(restoredVm.uiState.value.hasUnsavedAltTextChanges)
    }

    private class FakeDraftEditorRepository(
        initialDrafts: List<Draft>,
    ) : DraftEditorRepository {
        private val store = initialDrafts.associateBy { it.id }.toMutableMap()
        val activePublishingDraftIds = mutableSetOf<String>()
        var failNextSaveWithStorageError = false
        var failNextSaveHistoryOnly = false
        var failNextAltTextSaveWithStorageError = false
        var blockNextAltTextSaveNoImage = false

        /** Có giá trị thì lần lưu alt text sẽ chờ tới khi deferred hoàn tất (giả lập lưu chậm). */
        var altTextSaveGate: CompletableDeferred<Unit>? = null

        /** Số lần [saveImageAltText] được gọi, kể cả lần bị chặn. */
        var altTextSaveCalls = 0

        /** Các giá trị alt text đã thật sự được lưu (sau khi qua kiểm tra). */
        val savedAltTexts = mutableListOf<String?>()

        override suspend fun getDraft(draftId: String): Draft? = store[draftId]

        override suspend fun hasActivePublishingPosts(draftId: String): Boolean =
            draftId in activePublishingDraftIds

        override suspend fun saveEditedDraft(draftId: String, newText: String): DraftSaveResult {
            if (failNextSaveWithStorageError) {
                failNextSaveWithStorageError = false
                return DraftSaveResult.StorageError(IllegalStateException("Simulated DB failure"))
            }
            val current = store[draftId] ?: return DraftSaveResult.NotFound
            if (draftId in activePublishingDraftIds) return DraftSaveResult.BlockedByActivePublish
            if (newText.isBlank()) return DraftSaveResult.BlockedBlankContent
            if (DraftCharacterCounter.evaluate(newText, current.channel).isOverLimit) {
                return DraftSaveResult.BlockedOverLimit
            }
            val updated = current.copy(text = newText, approved = false)
            store[draftId] = updated
            if (failNextSaveHistoryOnly) {
                failNextSaveHistoryOnly = false
                return DraftSaveResult.SavedWithoutHistory(updated, IllegalStateException("Simulated history error"))
            }
            return DraftSaveResult.Saved(updated)
        }

        override suspend fun saveImageAltText(draftId: String, altText: String?): DraftSaveResult {
            altTextSaveCalls++
            altTextSaveGate?.await()
            if (blockNextAltTextSaveNoImage) {
                blockNextAltTextSaveNoImage = false
                return DraftSaveResult.BlockedNoImage
            }
            if (failNextAltTextSaveWithStorageError) {
                failNextAltTextSaveWithStorageError = false
                return DraftSaveResult.StorageError(IllegalStateException("Simulated DB failure"))
            }
            val current = store[draftId] ?: return DraftSaveResult.NotFound
            if (draftId in activePublishingDraftIds) return DraftSaveResult.BlockedByActivePublish
            if (ImageAltTextRules.isOverLimit(altText)) return DraftSaveResult.BlockedOverLimit
            savedAltTexts += altText
            val updated = current.copy(imageAltText = ImageAltTextRules.normalize(altText), approved = false)
            store[draftId] = updated
            if (failNextSaveHistoryOnly) {
                failNextSaveHistoryOnly = false
                return DraftSaveResult.SavedWithoutHistory(updated, IllegalStateException("Simulated history error"))
            }
            return DraftSaveResult.Saved(updated)
        }
    }

    private companion object {
        const val SAVED_ALT_TEXT = "Robot đang viết bên bàn gỗ."
    }
}
