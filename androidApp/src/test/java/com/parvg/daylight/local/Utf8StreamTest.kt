package com.parvg.daylight.local

import org.junit.Assert.assertEquals
import org.junit.Test

/** Streamed model pieces can end inside a character: only whole characters are passed on. */
class Utf8StreamTest {
    @Test fun keepsAnIncompleteCharacterForTheNextPiece() {
        val text = "4 PM ☕ 💧".encodeToByteArray()
        for (cut in 0..text.size) {
            val prefix = text.copyOf(cut)
            val whole = LocalFlash.completeUtf8(prefix)
            // Whatever is passed on decodes cleanly and nothing complete is held back.
            assertEquals(String(prefix, 0, whole, Charsets.UTF_8).encodeToByteArray().size, whole)
            val decoded = String(prefix, 0, whole, Charsets.UTF_8)
            assert(text.decodeToString().startsWith(decoded))
        }
        assertEquals(text.size, LocalFlash.completeUtf8(text))
        assertEquals(0, LocalFlash.completeUtf8("💧".encodeToByteArray().copyOf(3)))
    }
}
