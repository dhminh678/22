package com.lttbdd.socialagent.data.comments

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommentClassificationWorkerTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun schedulesNetworkWorkAndKeepsWakeupsForCommentsArrivingDuringPreviousRun() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val scheduler = WorkManagerCommentClassificationScheduler(context)
        scheduler.schedule()
        scheduler.schedule()
        val work = WorkManager.getInstance(context).getWorkInfosForUniqueWork(CommentClassificationWorker.WORK_NAME).get()
        assertEquals(2, work.size)
        assertTrue(work.all { it.constraints.requiredNetworkType == NetworkType.CONNECTED })
        assertEquals(1, work.count { it.state == androidx.work.WorkInfo.State.ENQUEUED })
        assertEquals(1, work.count { it.state == androidx.work.WorkInfo.State.BLOCKED })
    }

    @Test
    fun perCommentFailureOrMissingConfigurationWaitsForNextSyncInsteadOfImmediatelyCallingAiAgain() = runTest {
        for (result in listOf(CommentClassificationResult(classified = 2, failed = 1), CommentClassificationResult(deferred = true))) {
            assertEquals(ListenableWorker.Result.success(), worker { result }.doWork())
        }
    }

    @Test
    fun storageFailureRetriesWithBoundedAttempts() = runTest {
        assertEquals(ListenableWorker.Result.retry(), worker { throw IOException("storage fixture") }.doWork())
        assertEquals(ListenableWorker.Result.failure(), worker(attempt = 2) { throw IOException("storage fixture") }.doWork())
    }

    @Test
    fun cancellationIsNeverConvertedToRetryOrSuccess() = runTest {
        val expected = CancellationException("cancel fixture")
        try {
            worker { throw expected }.doWork()
            throw AssertionError("Cancellation swallowed")
        } catch (actual: CancellationException) {
            assertTrue(actual === expected)
        }
    }

    private fun worker(attempt: Int = 0, action: CommentClassification): CommentClassificationWorker =
        TestListenableWorkerBuilder<CommentClassificationWorker>(context)
            .setRunAttemptCount(attempt)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    CommentClassificationWorker(appContext, workerParameters, action)
            }).build()
}
