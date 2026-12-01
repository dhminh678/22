package com.lttbdd.socialagent.feature.review

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lttbdd.socialagent.R
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Draft
import com.lttbdd.socialagent.data.review.ImageAltTextRules
import com.lttbdd.socialagent.data.review.PrePublishWarning
import com.lttbdd.socialagent.data.review.PrePublishWarningAnalyzer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel quản lý xem trước theo giao diện từng kênh, chỉnh sửa thủ công và đếm ký tự
 * theo giới hạn [ChannelType.maxChars] (F4, Issue #34), cùng xem và sửa alt text của ảnh (Issue #64).
 */
@HiltViewModel
class DraftPreviewViewModel @Inject constructor(
    private val repository: DraftEditorRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DraftPreviewUiState())
    val uiState: StateFlow<DraftPreviewUiState> = _uiState.asStateFlow()

    private val _events = Channel<DraftPreviewEvent>(Channel.BUFFERED)
    val events: Flow<DraftPreviewEvent> = _events.receiveAsFlow()

    /** Lần lưu alt text đang chạy (#64), dùng để bỏ qua lần bấm "Lưu alt text" thứ hai khi lần đầu chưa xong. */
    private var altTextSaveJob: Job? = null

    init {
        loadDraft()
    }

    private fun loadDraft() {
        viewModelScope.launch {
            val draftId = savedStateHandle.get<String>(ARG_DRAFT_ID)
            val draft = if (!draftId.isNullOrBlank()) {
                repository.getDraft(draftId)
            } else {
                null
            }

            if (draft == null) {
                _uiState.value = DraftPreviewUiState(
                    isLoading = false,
                    isDraftNotFound = true,
                )
                return@launch
            }

            val isLocked = repository.hasActivePublishingPosts(draft.id)
            val restoredText = savedStateHandle.get<String>(KEY_EDITED_TEXT)
            val restoredAltText = savedStateHandle.get<String>(KEY_EDITED_ALT_TEXT)
            val restoredChannel = savedStateHandle.get<String>(KEY_SELECTED_CHANNEL)
                ?.let { name -> ChannelType.entries.firstOrNull { it.name == name } }

            val activeChannel = restoredChannel ?: draft.channel
            val activeText = if (isLocked) draft.text else (restoredText ?: draft.text)
            val savedAltText = draft.imageAltText.orEmpty()
            val activeAltText = if (isLocked) savedAltText else (restoredAltText ?: savedAltText)

            _uiState.value = buildState(
                isLoading = false,
                isEditingLockedByPublishing = isLocked,
                draft = draft,
                selectedChannel = activeChannel,
                editedText = activeText,
                editedAltText = activeAltText,
                showBlankError = false,
            )
        }
    }

    /** Tải lại bản nháp mới nhất từ DB sau khi người dùng khôi phục phiên bản ở màn Lịch sử (#62). */
    fun reloadDraftFromStorage() {
        savedStateHandle.remove<String>(KEY_EDITED_TEXT)
        savedStateHandle.remove<String>(KEY_EDITED_ALT_TEXT)
        loadDraft()
    }

    /** Cập nhật nội dung khi người dùng sửa tay và tính lại bộ đếm ký tự theo thời gian thực. */
    fun onTextChanged(newText: String) {
        var didUpdate = false
        _uiState.update { current ->
            if (current.isEditingLockedByPublishing || newText == current.editedText) {
                return@update current
            }
            didUpdate = true
            buildState(
                isLoading = current.isLoading,
                isEditingLockedByPublishing = current.isEditingLockedByPublishing,
                draft = current.draft,
                selectedChannel = current.selectedChannel,
                editedText = newText,
                editedAltText = current.editedAltText,
                showBlankError = true,
            )
        }
        if (didUpdate) {
            persistEditedTextSafely(newText)
        }
    }

    /** Cập nhật alt text người dùng đang sửa (Issue #64) và tính lại bộ đếm ký tự. */
    fun onAltTextChanged(newAltText: String) {
        var didUpdate = false
        _uiState.update { current ->
            if (current.isEditingLockedByPublishing || newAltText == current.editedAltText) {
                return@update current
            }
            didUpdate = true
            buildState(
                isLoading = current.isLoading,
                isEditingLockedByPublishing = current.isEditingLockedByPublishing,
                draft = current.draft,
                selectedChannel = current.selectedChannel,
                editedText = current.editedText,
                editedAltText = newAltText,
                showBlankError = current.textErrorRes == R.string.preview_error_empty,
                cachedWarnings = current.prePublishWarnings,
            )
        }
        if (didUpdate) {
            persistEditedAltTextSafely(newAltText)
        }
    }

    /**
     * Chuyển kênh xem trước (Facebook Page / LinkedIn): chỉ đổi giao diện xem trước và bộ đếm hiển thị,
     * KHÔNG làm thay đổi kênh thật (`draft.channel`) của bản nháp khi lưu.
     */
    fun onChannelPreviewSelected(channel: ChannelType) {
        var didUpdate = false
        _uiState.update { current ->
            if (channel == current.selectedChannel) return@update current
            didUpdate = true
            buildState(
                isLoading = current.isLoading,
                isEditingLockedByPublishing = current.isEditingLockedByPublishing,
                draft = current.draft,
                selectedChannel = channel,
                editedText = current.editedText,
                editedAltText = current.editedAltText,
                showBlankError = current.textErrorRes == R.string.preview_error_empty,
                cachedWarnings = current.prePublishWarnings,
            )
        }
        if (didUpdate) {
            savedStateHandle[KEY_SELECTED_CHANNEL] = channel.name
        }
    }

    /** Khôi phục nội dung về bản nháp đã lưu gần nhất. */
    fun onResetEdits() {
        var restoredText: String? = null
        _uiState.update { current ->
            if (current.isEditingLockedByPublishing) return@update current
            val originalText = current.draft?.text.orEmpty()
            restoredText = originalText
            buildState(
                isLoading = current.isLoading,
                isEditingLockedByPublishing = current.isEditingLockedByPublishing,
                draft = current.draft,
                selectedChannel = current.selectedChannel,
                editedText = originalText,
                editedAltText = current.editedAltText,
                showBlankError = false,
            )
        }
        restoredText?.let { persistEditedTextSafely(it) }
    }

    /**
     * Lưu nội dung đã chỉnh sửa xuống Room theo kênh thật của bản nháp (`draft.channel`).
     */
    fun onSaveClicked() {
        val current = _uiState.value
        val draft = current.draft ?: return
        if (current.isEditingLockedByPublishing) {
            _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_publishing_locked_warning))
            return
        }

        if (current.editedText.isBlank()) {
            _uiState.update { it.copy(textErrorRes = R.string.preview_error_empty, canSave = false) }
            return
        }
        if (DraftCharacterCounter.evaluate(current.editedText, draft.channel).isOverLimit) {
            _uiState.update { it.copy(textErrorRes = R.string.preview_error_over_limit, canSave = false) }
            return
        }

        viewModelScope.launch {
            when (val result = repository.saveEditedDraft(draft.id, current.editedText)) {
                is DraftSaveResult.Saved -> {
                    val saved = result.draft
                    persistEditedTextSafely(saved.text)
                    _uiState.value = buildState(
                        isLoading = false,
                        isEditingLockedByPublishing = false,
                        draft = saved,
                        selectedChannel = current.selectedChannel,
                        editedText = saved.text,
                        editedAltText = _uiState.value.editedAltText,
                        showBlankError = false,
                    )
                    _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_save_success))
                }
                is DraftSaveResult.SavedWithoutHistory -> {
                    val saved = result.draft
                    persistEditedTextSafely(saved.text)
                    _uiState.value = buildState(
                        isLoading = false,
                        isEditingLockedByPublishing = false,
                        draft = saved,
                        selectedChannel = current.selectedChannel,
                        editedText = saved.text,
                        editedAltText = _uiState.value.editedAltText,
                        showBlankError = false,
                    )
                    _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_save_success_without_history))
                }
                DraftSaveResult.BlockedByActivePublish -> lockEditingByActivePublish()
                DraftSaveResult.BlockedBlankContent -> {
                    _uiState.update { it.copy(textErrorRes = R.string.preview_error_empty, canSave = false) }
                }
                DraftSaveResult.BlockedOverLimit -> {
                    _uiState.update { it.copy(textErrorRes = R.string.preview_error_over_limit, canSave = false) }
                }
                DraftSaveResult.NotFound -> {
                    _uiState.value = DraftPreviewUiState(isLoading = false, isDraftNotFound = true)
                }
                // BlockedNoImage chỉ xảy ra khi lưu alt text; xử lý như lỗi lưu để `when` đủ nhánh.
                DraftSaveResult.BlockedNoImage, is DraftSaveResult.StorageError -> {
                    _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_save_failed))
                }
            }
        }
    }

    /**
     * Lưu alt text của ảnh (Issue #64), tách khỏi nút lưu nội dung bài. Alt text trống được lưu thành `null`.
     * Lưu thành công thì bản nháp bị thu hồi duyệt; nội dung bài đang sửa dở (nếu có) được giữ nguyên.
     */
    fun onSaveAltTextClicked() {
        val current = _uiState.value
        val draft = current.draft ?: return
        if (current.isEditingLockedByPublishing) {
            _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_publishing_locked_warning))
            return
        }
        if (!current.canSaveAltText) return
        // Chống bấm đúp: lần lưu trước chưa xong thì bỏ qua, tránh hai lần ghi và hai Snackbar.
        if (altTextSaveJob?.isActive == true) return

        altTextSaveJob = viewModelScope.launch {
            val altText = ImageAltTextRules.normalize(current.editedAltText)
            when (val result = repository.saveImageAltText(draft.id, altText)) {
                is DraftSaveResult.Saved -> onAltTextSaved(result.draft, R.string.preview_alt_text_save_success)
                is DraftSaveResult.SavedWithoutHistory ->
                    onAltTextSaved(result.draft, R.string.preview_alt_text_save_success_without_history)
                DraftSaveResult.BlockedByActivePublish -> lockEditingByActivePublish()
                DraftSaveResult.BlockedOverLimit -> {
                    _uiState.update {
                        it.copy(altTextErrorRes = R.string.preview_alt_text_error_over_limit, canSaveAltText = false)
                    }
                }
                DraftSaveResult.NotFound -> {
                    _uiState.value = DraftPreviewUiState(isLoading = false, isDraftNotFound = true)
                }
                DraftSaveResult.BlockedBlankContent,
                DraftSaveResult.BlockedNoImage,
                is DraftSaveResult.StorageError,
                -> {
                    _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_alt_text_save_failed))
                }
            }
        }
    }

    private fun onAltTextSaved(saved: Draft, @StringRes messageRes: Int) {
        val savedAltText = saved.imageAltText.orEmpty()
        persistEditedAltTextSafely(savedAltText)
        _uiState.update { current ->
            buildState(
                isLoading = false,
                isEditingLockedByPublishing = false,
                draft = saved,
                selectedChannel = current.selectedChannel,
                editedText = current.editedText,
                editedAltText = savedAltText,
                showBlankError = current.textErrorRes == R.string.preview_error_empty,
            )
        }
        _events.trySend(DraftPreviewEvent.ShowMessage(messageRes))
    }

    /** Bản nháp vừa có bài chờ đăng/đang đăng: khoá sửa cả nội dung lẫn alt text và báo cho người dùng. */
    private fun lockEditingByActivePublish() {
        _uiState.update {
            buildState(
                isLoading = false,
                isEditingLockedByPublishing = true,
                draft = it.draft,
                selectedChannel = it.selectedChannel,
                editedText = it.editedText,
                editedAltText = it.editedAltText,
                showBlankError = false,
            )
        }
        _events.trySend(DraftPreviewEvent.ShowMessage(R.string.preview_publishing_locked_warning))
    }

    /**
     * Giới hạn dung lượng lưu vào [SavedStateHandle] để tránh `TransactionTooLargeException`
     * khi người dùng soạn bài Facebook rất dài (tới 63.206 ký tự).
     */
    private fun persistEditedTextSafely(text: String) {
        if (text.length <= MAX_SAVED_STATE_CHARS) {
            savedStateHandle[KEY_EDITED_TEXT] = text
        } else {
            savedStateHandle.remove<String>(KEY_EDITED_TEXT)
        }
    }

    private fun persistEditedAltTextSafely(altText: String) {
        if (altText.length <= MAX_SAVED_STATE_CHARS) {
            savedStateHandle[KEY_EDITED_ALT_TEXT] = altText
        } else {
            savedStateHandle.remove<String>(KEY_EDITED_ALT_TEXT)
        }
    }

    private fun buildState(
        isLoading: Boolean,
        isEditingLockedByPublishing: Boolean,
        draft: Draft?,
        selectedChannel: ChannelType,
        editedText: String,
        editedAltText: String,
        showBlankError: Boolean,
        cachedWarnings: List<PrePublishWarning>? = null,
    ): DraftPreviewUiState {
        val previewCount = DraftCharacterCounter.evaluate(editedText, selectedChannel)
        val draftChannelOverLimit = draft != null &&
            DraftCharacterCounter.evaluate(editedText, draft.channel).isOverLimit
        val errorRes = when {
            draftChannelOverLimit -> R.string.preview_error_over_limit
            showBlankError && editedText.isBlank() -> R.string.preview_error_empty
            else -> null
        }
        val hasUnsavedChanges = draft != null && !isEditingLockedByPublishing && editedText != draft.text
        val canSave = draft != null &&
            !isEditingLockedByPublishing &&
            DraftCharacterCounter.canSave(editedText, draft.channel)

        // Alt text (Issue #64): chỉ có ý nghĩa khi bản nháp có ảnh; so sánh sau chuẩn hoá để khoảng trắng thừa
        // không bị coi là thay đổi.
        val hasImage = draft?.imageUri != null
        val altTextCount = ImageAltTextCounter.evaluate(editedAltText)
        val hasUnsavedAltTextChanges = hasImage &&
            !isEditingLockedByPublishing &&
            ImageAltTextRules.normalize(editedAltText) != draft?.imageAltText

        return DraftPreviewUiState(
            isLoading = isLoading,
            isDraftNotFound = draft == null && !isLoading,
            isEditingLockedByPublishing = isEditingLockedByPublishing,
            draft = draft,
            selectedChannel = selectedChannel,
            editedText = editedText,
            characterCount = previewCount,
            hasUnsavedChanges = hasUnsavedChanges,
            canSave = canSave,
            textErrorRes = errorRes,
            prePublishWarnings = cachedWarnings ?: PrePublishWarningAnalyzer.analyze(editedText),
            hasImage = hasImage,
            isAltTextMissing = hasImage && draft?.imageAltText == null,
            editedAltText = editedAltText,
            altTextCount = altTextCount,
            hasUnsavedAltTextChanges = hasUnsavedAltTextChanges,
            canSaveAltText = hasUnsavedAltTextChanges && !altTextCount.isOverLimit,
            altTextErrorRes = if (altTextCount.isOverLimit) R.string.preview_alt_text_error_over_limit else null,
        )
    }

    companion object {
        const val ARG_DRAFT_ID = "draftId"
        const val MAX_SAVED_STATE_CHARS = 8_000
        private const val KEY_EDITED_TEXT = "preview_edited_text"
        private const val KEY_EDITED_ALT_TEXT = "preview_edited_alt_text"
        private const val KEY_SELECTED_CHANNEL = "preview_selected_channel"
    }
}
