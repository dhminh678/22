package com.lttbdd.socialagent.feature.publishing

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import com.lttbdd.socialagent.R
import com.lttbdd.socialagent.core.ui.components.AppDialog
import com.lttbdd.socialagent.core.ui.components.AppSnackbar
import com.lttbdd.socialagent.databinding.FragmentPublishStatusBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/** Màn Trạng thái đăng (F5, #36), mở từ tab Bài viết. */
@AndroidEntryPoint
class PublishStatusFragment : Fragment() {

    private var _binding: FragmentPublishStatusBinding? = null
    private val binding get() = _binding!!

    private val viewModel: PublishStatusViewModel by viewModels()
    private lateinit var adapter: PublishStatusAdapter

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPublishStatusBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // android:accessibilityHeading trong XML cần API 28, nên đặt qua ViewCompat.
        ViewCompat.setAccessibilityHeading(binding.tvHeaderTitle, true)
        adapter = PublishStatusAdapter(
            onPublishAll = viewModel::onPublishAll,
            onPublishChannel = viewModel::onPublishChannel,
            onConfirmPublished = viewModel::onConfirmPublishedRequested,
            onRequeue = viewModel::onRequeueRequested,
            onOpenPost = ::openPost,
        )
        binding.rvTopics.layoutManager = LinearLayoutManager(requireContext())
        binding.rvTopics.adapter = adapter
        binding.emptyState.setContent(
            title = getString(R.string.publish_status_empty_title),
            message = getString(R.string.publish_status_empty_message),
        )

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch { viewModel.events.collect(::handleEvent) }
            }
        }
    }

    private fun render(state: PublishStatusUiState) {
        binding.loadingIndicator.isVisible = state.isLoading
        binding.emptyState.isVisible = !state.isLoading && state.topics.isEmpty()
        binding.rvTopics.isVisible = !state.isLoading && state.topics.isNotEmpty()
        adapter.submitList(state.topics)
    }

    private fun handleEvent(event: PublishStatusEvent) {
        when (event) {
            is PublishStatusEvent.ShowMessage -> {
                if (event.messageRes in setOf(R.string.review_publish_destination_required, R.string.publish_status_some_destinations_required)) {
                    AppDialog.show(
                        context = requireContext(),
                        titleRes = R.string.publish_destination_title,
                        messageRes = event.messageRes,
                    )
                } else {
                    AppSnackbar.show(binding.root, event.messageRes)
                }
            }
            is PublishStatusEvent.ConfirmRequeue -> AppDialog.show(
                context = requireContext(),
                titleRes = R.string.publish_status_requeue_dialog_title,
                messageRes = R.string.publish_status_requeue_dialog_message,
                positiveActionRes = R.string.publish_status_requeue_action,
                negativeActionRes = R.string.action_cancel,
                onPositiveAction = { viewModel.onRequeueConfirmed(event.postId) },
            )
            is PublishStatusEvent.ConfirmPublished -> AppDialog.show(
                context = requireContext(),
                titleRes = R.string.publish_status_confirm_published_dialog_title,
                messageRes = R.string.publish_status_confirm_published_dialog_message,
                positiveActionRes = R.string.publish_status_confirm_published_action,
                negativeActionRes = R.string.action_cancel,
                onPositiveAction = { viewModel.onConfirmPublished(event.postId) },
            )
            // Câu có số đếm nên dựng sẵn chuỗi; hiện lâu hơn vì người dùng cần đọc kênh nào lỗi.
            is PublishStatusEvent.PublishAllPartial ->
                Snackbar.make(binding.root, partialMessage(event), Snackbar.LENGTH_LONG).show()
        }
    }

    /**
     * "Đăng tất cả" có kênh lỗi (#111): nêu số kênh đã vào hàng đợi và số kênh lỗi.
     * Không kênh nào vào được hàng đợi thì chỉ nêu số kênh lỗi, không hiện "0 kênh…".
     */
    private fun partialMessage(event: PublishStatusEvent.PublishAllPartial): String {
        val failed = resources.getQuantityString(R.plurals.publish_status_channels_failed, event.failed, event.failed)
        if (event.queued == 0) return getString(R.string.publish_status_publish_all_failed, failed)
        return getString(
            R.string.publish_status_publish_all_partial,
            resources.getQuantityString(R.plurals.publish_status_channels_queued, event.queued, event.queued),
            failed,
        )
    }

    /** Mở bài gốc bằng trình duyệt hoặc app mạng xã hội (#40). URL đã được ViewModel kiểm tra là http/https. */
    private fun openPost(url: String) {
        if (!PostLinkOpener.open(requireContext(), url)) {
            AppSnackbar.show(binding.root, R.string.publish_status_open_failed)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
