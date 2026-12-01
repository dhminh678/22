package com.lttbdd.socialagent.feature.review

import com.lttbdd.socialagent.data.review.ImageAltTextRules

/**
 * Bộ đếm ký tự của ô sửa alt text (F4 [N], Issue #64): đếm như [ImageAltTextRules.countCharacters] (code point sau
 * NFC, bỏ khoảng trắng hai đầu) và dùng cùng mức cảnh báo với bộ đếm bài viết của #34.
 */
object ImageAltTextCounter {

    private const val NEAR_LIMIT_RATIO = 0.9

    fun evaluate(altText: String): CharacterCountStatus {
        val current = ImageAltTextRules.countCharacters(altText)
        val max = ImageAltTextRules.MAX_CHARS
        val level = when {
            current > max -> CharacterLimitLevel.EXCEEDED
            current >= (max * NEAR_LIMIT_RATIO).toInt() -> CharacterLimitLevel.NEAR_LIMIT
            else -> CharacterLimitLevel.NORMAL
        }
        return CharacterCountStatus(
            currentLength = current,
            maxChars = max,
            remainingChars = max - current,
            level = level,
        )
    }
}
