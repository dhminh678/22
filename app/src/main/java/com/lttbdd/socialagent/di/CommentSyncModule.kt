package com.lttbdd.socialagent.di

import com.lttbdd.socialagent.data.comments.ClassifyingCommentSync
import com.lttbdd.socialagent.data.comments.CommentClassificationScheduler
import com.lttbdd.socialagent.data.comments.CommentSync
import com.lttbdd.socialagent.data.comments.CommentSyncRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal object CommentSyncModule {
    @Provides
    fun bindCommentSync(repository: CommentSyncRepository, scheduler: CommentClassificationScheduler): CommentSync =
        ClassifyingCommentSync(repository, scheduler)
}
