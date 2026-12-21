package com.neptype.voice

import com.neptype.voice.overlay.TextInserter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInserterHintTest {

    @Test
    fun `strips hint when isShowingHint is true`() {
        val res = TextInserter.resolveExistingText(
            rawText = "Message",
            hintText = "Message",
            isShowingHint = true,
            selStart = -1,
            selEnd = -1
        )
        assertEquals("", res.text)
        assertFalse(res.preferPasteFallback)
    }

    @Test
    fun `strips WhatsApp leaked hint when text equals hintText even if isShowingHint is false`() {
        val res = TextInserter.resolveExistingText(
            rawText = "Message",
            hintText = "Message",
            isShowingHint = false,
            selStart = -1,
            selEnd = -1
        )
        assertEquals("", res.text)
        assertFalse(res.preferPasteFallback)
    }

    @Test
    fun `strips known placeholder when hintText is null and selection is unset or zero`() {
        val res = TextInserter.resolveExistingText(
            rawText = "Message",
            hintText = null,
            isShowingHint = false,
            selStart = -1,
            selEnd = -1
        )
        assertEquals("", res.text)
        assertFalse(res.preferPasteFallback)

        val resZero = TextInserter.resolveExistingText(
            rawText = "Type a message",
            hintText = null,
            isShowingHint = false,
            selStart = 0,
            selEnd = 0
        )
        assertEquals("", resZero.text)
        assertFalse(resZero.preferPasteFallback)
    }

    @Test
    fun `uses paste fallback when placeholder word has nonzero cursor and null hint`() {
        val res = TextInserter.resolveExistingText(
            rawText = "Message",
            hintText = null,
            isShowingHint = false,
            selStart = 7,
            selEnd = 7
        )
        assertTrue(res.preferPasteFallback)
    }

    @Test
    fun `preserves normal existing text for append`() {
        val res = TextInserter.resolveExistingText(
            rawText = "नमस्ते",
            hintText = "Message",
            isShowingHint = false,
            selStart = 6,
            selEnd = 6
        )
        assertEquals("नमस्ते", res.text)
        assertFalse(res.preferPasteFallback)
    }
}
