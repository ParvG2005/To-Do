package daylight.core

import kotlin.test.*

class ProfileTest {
    @Test fun initialsWorkInAnyScript() {
        val expected = mapOf(
            "Aanya" to "A", "aanya sharma" to "AS", "Mary Ann Smith" to "MS", "Jean-Luc Picard" to "JP", "  Madonna  " to "M",
            "आन्या" to "आ", "प्रिया शर्मा" to "प्रिश", "王小明" to "王", "山田 太郎" to "山太", "김민지" to "김",
            "Élodie" to "É", "E\u0301lodie Roux" to "E\u0301R", "ß" to "ß", "გიორგი" to "გ", "иван петров" to "ИП",
            "محمد علي" to "م\u200Cع", "(Sam) O’Neil" to "SO", "50 Cent" to "5C", "𝓐nya" to "𝓐")
        assertEquals(expected, expected.mapValues { initials(it.key) })
    }

    @Test fun initialsNeverCutAnEmojiInHalf() {
        val expected = mapOf("🦄" to "🦄", "Aanya 🦄" to "A", "🦄 Aanya" to "A", "👩🏽‍🚀" to "👩🏽‍🚀", "👨‍👩‍👧 🌞" to "👨‍👩‍👧", "🇮🇳🇫🇷" to "🇮🇳",
            "❤️‍🔥 x" to "X", "1️⃣" to "1️⃣", "..." to "", "" to "")
        assertEquals(expected, expected.mapValues { initials(it.key) })
    }
}
