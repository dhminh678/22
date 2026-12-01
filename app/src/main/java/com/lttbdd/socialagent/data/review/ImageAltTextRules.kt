package com.lttbdd.socialagent.data.review

import java.text.Normalizer

/**
 * Quy tắc chung cho alt text của ảnh trong bản nháp (F4 [N], Issue #64), dùng cho cả alt text do agent sinh
 * (`data/ai`) lẫn alt text người dùng sửa ở màn duyệt.
 *
 * - Đếm ký tự theo Unicode code point sau chuẩn hoá NFC, giống bộ đếm ký tự của #34.
 * - Alt text là một dòng: xuống dòng được đổi thành khoảng trắng.
 * - Chuỗi trắng nghĩa là không có alt text (`null`), không lưu chuỗi rỗng.
 */
object ImageAltTextRules {

    /** Giới hạn cứng của alt text. */
    const val MAX_CHARS = 250

    private val lineBreaks = Regex("""\s*[\r\n]+\s*""")

    /** Chuẩn hoá NFC, gộp xuống dòng thành khoảng trắng và bỏ khoảng trắng hai đầu; chuỗi trắng trả `null`. */
    fun normalize(raw: String?): String? {
        if (raw == null) return null
        val text = Normalizer.normalize(raw, Normalizer.Form.NFC)
            .replace(lineBreaks, " ")
            .trim()
        return text.ifEmpty { null }
    }

    /** Số ký tự của alt text sau khi chuẩn hoá theo [normalize]. */
    fun countCharacters(raw: String?): Int {
        val text = normalize(raw) ?: return 0
        return text.codePointCount(0, text.length)
    }

    fun isOverLimit(raw: String?): Boolean = countCharacters(raw) > MAX_CHARS
}
