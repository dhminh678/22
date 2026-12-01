package com.lttbdd.socialagent.data.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.lttbdd.socialagent.core.model.ChannelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DraftImageTemplateTest {
    @Test
    fun longVietnameseTitleRendersInsideTheSafeAreaForBothChannels() {
        for (channel in ChannelType.entries) {
            val layout = ChannelImage.forChannel(channel)
            val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
            try {
                val title = "Tiếng Việt có dấu và tiêu đề dài ".repeat(60)
                val body = "Một đoạn nội dung có dấu để xem trước, đủ dài để chiếm hết số dòng tối đa. ".repeat(40)
                val request = ChannelImageRequest("topic", channel, "Coffee", body, title)
                drawChannelTemplate(Canvas(bitmap), request)
                assertEquals(layout.width, bitmap.width)
                assertEquals(layout.height, bitmap.height)

                val inset = if (channel == ChannelType.FACEBOOK) 72 else 104
                val top = if (channel == ChannelType.FACEBOOK) 100 else 258
                // clipRect giấu chữ tràn nên kiểm pixel là chưa đủ: tổng chiều cao hai khối chữ phải nằm gọn trong vùng.
                val (heading, summary) = templateBlocks(request, layout.width - inset * 2)
                assertEquals(3, heading.lineCount)
                assertEquals(3, summary.lineCount)
                val textHeight = heading.height + TEMPLATE_BLOCK_GAP + summary.height
                assertTrue("$channel: $textHeight", textHeight <= layout.height - inset - top)
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                var whiteTextPixels = 0
                for ((index, color) in pixels.withIndex()) {
                    if (color != Color.WHITE) continue
                    val x = index % bitmap.width
                    val y = index / bitmap.width
                    assertTrue(x in inset until bitmap.width - inset)
                    assertTrue(y in top until bitmap.height - inset)
                    whiteTextPixels++
                }
                assertTrue(whiteTextPixels > 100)
            } finally {
                bitmap.recycle()
            }
        }
    }
}
