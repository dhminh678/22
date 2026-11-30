package com.lttbdd.socialagent.feature.comments

import android.app.Application
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.lttbdd.socialagent.R
import com.lttbdd.socialagent.core.model.ChannelType
import com.lttbdd.socialagent.core.model.Comment
import com.lttbdd.socialagent.core.model.CommentCategory
import com.lttbdd.socialagent.core.model.CommentStatus
import com.lttbdd.socialagent.databinding.ItemInboxCommentBinding
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CommentInboxCategoryTest {
    @Test
    fun allFiveCategoriesAndUnclassifiedAreLocalizedAndRecycledRowsDoNotKeepOldLabels() {
        for ((language, expected) in listOf(
            "en" to listOf("Question", "Praise", "Feedback", "Negative", "Spam", "Unclassified"),
            "vi" to listOf("Câu hỏi", "Khen", "Góp ý", "Tiêu cực", "Spam", "Chưa phân loại"),
        )) {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val config = Configuration(application.resources.configuration).apply { setLocale(Locale(language)) }
            val context = ContextThemeWrapper(application.createConfigurationContext(config), R.style.Theme_SocialAgent)
            val adapter = CommentInboxAdapter()
            val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
            val binding = ItemInboxCommentBinding.bind(holder.itemView)
            val categories: List<CommentCategory?> = CommentCategory.entries + listOf(null)
            for ((index, category) in categories.withIndex()) {
                holder.bind(CommentInboxItem(Comment("c", ChannelType.FACEBOOK, "123_1", "Author", "Comment", 0,
                    category, CommentStatus.REPLIED), null))
                assertEquals(context.getString(R.string.comment_inbox_category, expected[index]), binding.category.text.toString())
                assertEquals(context.getString(R.string.comment_inbox_status_replied), binding.status.text.toString())
            }
        }
    }
}
