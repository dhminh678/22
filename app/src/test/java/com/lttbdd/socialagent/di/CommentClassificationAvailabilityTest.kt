package com.lttbdd.socialagent.di

import com.lttbdd.socialagent.core.model.LlmProvider
import com.lttbdd.socialagent.core.model.LlmTask
import com.lttbdd.socialagent.data.ai.ProviderKeyAvailability
import com.lttbdd.socialagent.data.ai.TaskModelResolver
import com.lttbdd.socialagent.data.ai.TaskModelSelection
import com.lttbdd.socialagent.data.ai.TaskModelSelectionStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentClassificationAvailabilityTest {
    @Test
    fun usesExistingClassificationSelectionAndProviderKeyStatusWithoutFallback() = runTest {
        var selection: TaskModelSelection? = null
        var hasKey = false
        val store = object : TaskModelSelectionStore {
            override suspend fun get(task: LlmTask): TaskModelSelection? {
                assertTrue(task == LlmTask.CLASSIFY_COMMENT)
                return selection
            }
            override suspend fun save(task: LlmTask, value: TaskModelSelection) { selection = value }
            override suspend fun clear(task: LlmTask) { selection = null }
        }
        val availability = CommentClassificationModule.availability(TaskModelResolver(store, ProviderKeyAvailability { hasKey }))
        assertFalse(availability.isAvailable())
        hasKey = true
        assertTrue(availability.isAvailable())
        selection = TaskModelSelection(LlmProvider.ANTHROPIC, "fixture-model")
        assertFalse(availability.isAvailable())
        selection = TaskModelSelection(LlmProvider.OPENAI, "gpt-4.1-mini")
        assertTrue(availability.isAvailable())
    }
}
