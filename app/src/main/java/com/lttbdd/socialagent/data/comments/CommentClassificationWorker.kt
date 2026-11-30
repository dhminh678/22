package com.lttbdd.socialagent.data.comments

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

internal fun interface CommentClassificationScheduler {
    fun schedule()
}

/** APPEND giữ lượt đánh thức đến trong khi worker trước đang xử lý snapshot cũ. */
@Singleton
internal class WorkManagerCommentClassificationScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : CommentClassificationScheduler {
    override fun schedule() {
        val request = OneTimeWorkRequestBuilder<CommentClassificationWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            CommentClassificationWorker.WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request,
        )
    }
}

@HiltWorker
internal class CommentClassificationWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val classification: CommentClassification,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        classification.classifyPending()
        // Lỗi AI/thiếu cấu hình để category null cho lượt đồng bộ hoặc khởi động sau; không lặp gọi AI tức thì.
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Lỗi kho ngoài từng request: thử lại có giới hạn; dữ liệu chưa gắn nhãn vẫn nằm trong Room.
        if (runAttemptCount < 2) Result.retry() else Result.failure()
    }

    companion object {
        internal const val WORK_NAME = "comment-classification"
    }
}
