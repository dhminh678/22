package com.lttbdd.socialagent.data.review

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageAltTextRulesTest {

    @Test
    fun `chuoi null hoac trang thi khong co alt text`() {
        assertNull(ImageAltTextRules.normalize(null))
        assertNull(ImageAltTextRules.normalize(""))
        assertNull(ImageAltTextRules.normalize("   \n\t "))
        assertEquals(0, ImageAltTextRules.countCharacters("   "))
    }

    @Test
    fun `bo khoang trang hai dau va doi xuong dong thanh khoang trang`() {
        assertEquals("Robot đang viết", ImageAltTextRules.normalize("  Robot đang viết \n"))
        assertEquals("Robot đang viết bên bàn", ImageAltTextRules.normalize("Robot đang viết\r\n  bên bàn"))
    }

    @Test
    fun `chuan hoa NFC va dem theo code point`() {
        val decomposed = Normalizer.normalize("Việt", Normalizer.Form.NFD)

        assertEquals("Việt", ImageAltTextRules.normalize(decomposed))
        assertEquals(4, ImageAltTextRules.countCharacters(decomposed))
        assertEquals(2, ImageAltTextRules.countCharacters("🙂🙂"))
    }

    @Test
    fun `gioi han 250 ky tu khong tinh khoang trang hai dau`() {
        val atLimit = "a".repeat(ImageAltTextRules.MAX_CHARS)

        assertEquals(250, ImageAltTextRules.MAX_CHARS)
        assertFalse(ImageAltTextRules.isOverLimit(atLimit))
        assertFalse(ImageAltTextRules.isOverLimit("  $atLimit  "))
        assertTrue(ImageAltTextRules.isOverLimit(atLimit + "a"))
        assertFalse(ImageAltTextRules.isOverLimit(null))
    }
}
