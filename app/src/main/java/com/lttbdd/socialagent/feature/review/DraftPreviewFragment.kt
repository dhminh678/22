package com.lttbdd.socialagent.feature.review

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.lttbdd.socialagent.R
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.ui.components.AppDialog
import com.lttbdd.socialagent.core.ui.components.AppSnackbar
import com.lttbdd.socialagent.databinding.FragmentDraftPreviewBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Màn hình xem trước bài viết theo giao diện từng kênh (Facebook Page / LinkedIn),
 * sửa tay nội dung và đếm ký tự theo giới hạn kênh (F4, Issue #34), xem và sửa alt text của ảnh (Issue #64).
 */
@AndroidEntryPoint
class DraftPreviewFragment : Fragment() {

    private var _binding: FragmentDraftPreviewBinding? = null
    private val binding get() = _binding!!

    private val viewModel: DraftPreviewViewModel by viewModels()

    private val unsavedChangesBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            AppDialog.show(
                context = requireContext(),
                titleRes = R.string.preview_discard_dialog_title,
                messageRes = R.string.preview_discard_dialog_message,
                positiveActionRes = R.string.preview_discard_action,
                negativeActionRes = R.string.preview_stay_action,
                onPositiveAction = {
                    isEnabled = false
                    if (!findNavController().navigateUp()) {
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                    }
                },
            )
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentDraftPreviewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            unsavedChangesBackCallback,
        )
        setupEmptyState()
        setupListeners()
        observeVersionRestoredResult()
        observeViewModel()
    }

    private fun observeVersionRestoredResult() {
        val currentEntry = findNavController().currentBackStackEntry ?: return
        currentEntry.savedStateHandle
            .getLiveData<Boolean>(DraftHistoryFragment.KEY_VERSION_RESTORED)
            .observe(viewLifecycleOwner) { restored ->
                if (restored == true) {
                    currentEntry.savedStateHandle.remove<Boolean>(DraftHistoryFragment.KEY_VERSION_RESTORED)
                    viewModel.reloadDraftFromStorage()
                }
            }
    }

    private fun setupEmptyState() {
        binding.emptyStateNotFound.setContent(
            title = getString(R.string.preview_not_found_title),
            message = getString(R.string.preview_not_found_message),
        )
    }

    private fun setupListeners() {
        binding.rgPreviewChannel.setOnCheckedChangeListener { _, checkedId ->
            val channel = if (checkedId == R.id.rbPreviewLinkedIn) {
                ChannelType.LINKEDIN
            } else {
                ChannelType.FACEBOOK
            }
            viewModel.onChannelPreviewSelected(channel)
        }

        binding.etDraftContent.doAfterTextChanged { editable ->
            viewModel.onTextChanged(editable?.toString().orEmpty())
        }

        binding.btnResetEdits.setOnClickListener {
            viewModel.onResetEdits()
        }

        binding.btnSaveEdits.setOnClickListener {
            viewModel.onSaveClicked()
        }

        binding.etImageAltText.doAfterTextChanged { editable ->
            viewModel.onAltTextChanged(editable?.toString().orEmpty())
        }

        binding.btnSaveAltText.setOnClickListener {
            viewModel.onSaveAltTextClicked()
        }

        binding.btnVersionHistory.setOnClickListener {
            val draftId = viewModel.uiState.value.draft?.id ?: return@setOnClickListener
            val navController = findNavController()
            if (navController.currentDestination?.id == R.id.draftPreviewFragment) {
                val args = Bundle().apply {
                    putString(DraftHistoryViewModel.ARG_DRAFT_ID, draftId)
                }
                navController.navigate(R.id.action_draft_preview_to_draft_history, args)
            }
        }
    }

    private fun observeViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        renderUiState(state)
                    }
                }
                launch {
                    viewModel.uiState.map { it.draft?.imageUri }.distinctUntilChanged().collectLatest { uri ->
                        renderDraftImage(uri)
                    }
                }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            is DraftPreviewEvent.ShowMessage -> {
                                AppSnackbar.show(binding.root, event.messageRes)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun renderDraftImage(value: String?) {
        binding.ivDraftImage.setImageDrawable(null)
        binding.ivDraftImage.isVisible = false
        binding.tvDraftImageUnavailable.isVisible = false
        // Dùng applicationContext cho tác vụ IO để không giữ Activity khi Fragment bị hủy giữa lúc giải mã ảnh.
        val appContext = requireContext().applicationContext
        val uri = value?.let(Uri::parse)?.takeIf {
            it.scheme == "content" && it.authority == "${appContext.packageName}.draft-images"
        }
        val image = if (uri == null) null else withContext(Dispatchers.IO) {
            try {
                appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) {
                null
            }
        }
        val currentBinding = _binding ?: return
        currentBinding.ivDraftImage.setImageBitmap(image)
        currentBinding.ivDraftImage.isVisible = image != null
        currentBinding.tvDraftImageUnavailable.isVisible = image == null
    }

    private fun renderUiState(state: DraftPreviewUiState) {
        binding.loadingIndicator.isVisible = state.isLoading
        binding.emptyStateNotFound.isVisible = !state.isLoading && state.isDraftNotFound
        binding.contentContainer.isVisible = !state.isLoading && !state.isDraftNotFound
        unsavedChangesBackCallback.isEnabled = state.hasUnsavedChanges || state.hasUnsavedAltTextChanges

        if (state.isLoading || state.isDraftNotFound) return

        // Cảnh báo & khóa sửa khi bản nháp đang có bài chờ đăng / đang đăng (F5)
        binding.tvPublishingLockedWarning.isVisible = state.isEditingLockedByPublishing
        binding.etDraftContent.isEnabled = !state.isEditingLockedByPublishing

        // Cập nhật bộ chọn kênh xem trước
        val targetRadioId = if (state.selectedChannel == ChannelType.LINKEDIN) {
            R.id.rbPreviewLinkedIn
        } else {
            R.id.rbPreviewFacebook
        }
        if (binding.rgPreviewChannel.checkedRadioButtonId != targetRadioId) {
            binding.rgPreviewChannel.check(targetRadioId)
        }

        // Hiển thị giao diện xem trước mô phỏng theo từng kênh
        renderChannelPreview(state.selectedChannel, state.editedText)

        // Đồng bộ ô nhập sửa tay (tránh nhảy con trỏ khi người dùng đang gõ)
        if (binding.etDraftContent.text?.toString() != state.editedText) {
            binding.etDraftContent.setText(state.editedText)
        }
        binding.layoutDraftContent.error = state.textErrorRes?.let { getString(it) }

        // Bộ đếm ký tự theo giới hạn kênh xem trước
        renderCharacterCounter(state.characterCount, state.selectedChannel, state.draft?.channel)

        // Cảnh báo nội dung trước khi đăng (số liệu chưa nguồn, PII, lời lẽ nhạy cảm)
        if (state.prePublishWarnings.isNotEmpty()) {
            binding.tvPrePublishWarnings.text =
                PrePublishWarningFormatter.formatBulletList(requireContext(), state.prePublishWarnings)
            binding.cardPrePublishWarnings.isVisible = true
        } else {
            binding.cardPrePublishWarnings.isVisible = false
        }

        // Nút Khôi phục và Lưu chỉnh sửa
        binding.btnResetEdits.isEnabled = state.hasUnsavedChanges
        binding.btnSaveEdits.isEnabled = state.canSave && state.hasUnsavedChanges

        renderImageAltText(state)
    }

    /** Phần alt text của ảnh (Issue #64): chỉ hiện khi bản nháp có ảnh. */
    private fun renderImageAltText(state: DraftPreviewUiState) {
        // TalkBack đọc alt text ĐÃ LƯU (nội dung sẽ đăng kèm ảnh), không đọc bản đang gõ dở.
        // Chưa có alt text thì đọc mô tả chung.
        binding.ivDraftImage.contentDescription =
            state.draft?.imageAltText ?: getString(R.string.preview_draft_image)
        binding.cardImageAltText.isVisible = state.hasImage
        if (!state.hasImage) return

        binding.tvAltTextMissing.isVisible = state.isAltTextMissing
        binding.etImageAltText.isEnabled = !state.isEditingLockedByPublishing
        // Đồng bộ ô nhập alt text (tránh nhảy con trỏ khi người dùng đang gõ)
        if (binding.etImageAltText.text?.toString() != state.editedAltText) {
            binding.etImageAltText.setText(state.editedAltText)
        }
        binding.layoutImageAltText.error = state.altTextErrorRes?.let { getString(it) }

        val count = state.altTextCount
        binding.tvAltTextCount.text = getString(
            R.string.preview_char_count_format,
            count.currentLength,
            count.maxChars,
        )
        binding.tvAltTextCount.setTextColor(ContextCompat.getColor(requireContext(), count.level.colorRes()))
        binding.btnSaveAltText.isEnabled = state.canSaveAltText
    }

    private fun CharacterLimitLevel.colorRes(): Int = when (this) {
        CharacterLimitLevel.NORMAL -> R.color.brand_on_surface_variant
        CharacterLimitLevel.NEAR_LIMIT -> R.color.brand_warning
        CharacterLimitLevel.EXCEEDED -> R.color.brand_error
    }

    private fun renderChannelPreview(channel: ChannelType, text: String) {
        val isLinkedIn = channel == ChannelType.LINKEDIN
        val shouldFoldLinkedIn = isLinkedIn &&
            DraftCharacterCounter.countCharacters(text) > LINKEDIN_FOLD_CHARS
        val previewBody = when {
            text.isBlank() -> getString(R.string.preview_placeholder_body)
            shouldFoldLinkedIn -> DraftCharacterCounter.truncateByCodePoints(text, LINKEDIN_FOLD_CHARS)
            else -> text
        }

        binding.tvPreviewAuthorName.setText(
            if (isLinkedIn) R.string.preview_linkedin_author else R.string.preview_facebook_author,
        )
        binding.tvPreviewMeta.setText(
            if (isLinkedIn) R.string.preview_linkedin_meta else R.string.preview_facebook_meta,
        )
        binding.tvPreviewBody.text = previewBody
        binding.tvPreviewSeeMore.isVisible = shouldFoldLinkedIn
        binding.tvPreviewActions.setText(
            if (isLinkedIn) R.string.preview_linkedin_actions else R.string.preview_facebook_actions,
        )
    }

    private fun renderCharacterCounter(
        status: CharacterCountStatus,
        selectedChannel: ChannelType,
        draftChannel: ChannelType?,
    ) {
        binding.tvCharCount.text = getString(
            R.string.preview_char_count_format,
            status.currentLength,
            status.maxChars,
        )
        binding.tvCharCount.setTextColor(ContextCompat.getColor(requireContext(), status.level.colorRes()))

        if (status.isOverLimit) {
            binding.tvCharExcess.text = getString(
                R.string.preview_char_excess_format,
                status.excessChars,
            )
            binding.tvCharExcess.isVisible = true
        } else {
            binding.tvCharExcess.isVisible = false
        }

        val showReferenceNote = status.isOverLimit &&
            draftChannel != null &&
            selectedChannel != draftChannel
        if (showReferenceNote) {
            val channelLabel = getString(
                if (draftChannel == ChannelType.LINKEDIN) {
                    R.string.compose_channel_linkedin
                } else {
                    R.string.compose_channel_facebook
                },
            )
            binding.tvPreviewReferenceNote.text = getString(
                R.string.preview_char_reference_note,
                channelLabel,
            )
            binding.tvPreviewReferenceNote.isVisible = true
        } else {
            binding.tvPreviewReferenceNote.isVisible = false
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private companion object {
        /** Ngưỡng ước lượng điểm gập nội dung trên feed LinkedIn (thực tế thay đổi theo thiết bị và số dòng). */
        const val LINKEDIN_FOLD_CHARS = 210
    }
}
