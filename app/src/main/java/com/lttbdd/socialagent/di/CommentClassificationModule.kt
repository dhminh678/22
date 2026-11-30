package com.lttbdd.socialagent.di

import com.lttbdd.socialagent.core.model.LlmTask
import com.lttbdd.socialagent.data.ai.TaskModelResolution
import com.lttbdd.socialagent.data.ai.TaskModelResolver
import com.lttbdd.socialagent.data.comments.CommentClassification
import com.lttbdd.socialagent.data.comments.CommentClassificationAvailability
import com.lttbdd.socialagent.data.comments.CommentClassificationRepository
import com.lttbdd.socialagent.data.comments.CommentClassificationScheduler
import com.lttbdd.socialagent.data.comments.WorkManagerCommentClassificationScheduler
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CommentClassificationModule {
    @Binds abstract fun classification(repository: CommentClassificationRepository): CommentClassification

    @Binds abstract fun scheduler(scheduler: WorkManagerCommentClassificationScheduler): CommentClassificationScheduler

    companion object {
        @Provides
        fun availability(resolver: TaskModelResolver): CommentClassificationAvailability =
            CommentClassificationAvailability { resolver.resolve(LlmTask.CLASSIFY_COMMENT) is TaskModelResolution.Ready }
    }
}
