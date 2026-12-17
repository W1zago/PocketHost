package com.pockethost.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogTailDecoderTest {

    @Test
    fun wholeLinesOnly() {
        val d = LogTailDecoder()
        assertEquals(listOf("a", "b"), d.feed("a\nb\nc".toByteArray()))
        assertTrue(d.hasPartial)
        assertEquals(listOf("cd"), d.feed("d\n".toByteArray()))
        assertFalse(d.hasPartial)
    }

    @Test
    fun noBlankLineFromTrailingNewline() {
        assertEquals(listOf("[12:00 INFO]: Done"), LogTailDecoder().feed("[12:00 INFO]: Done\n".toByteArray()))
    }

    @Test
    fun crlfStripped() {
        assertEquals(listOf("x"), LogTailDecoder().feed("x\r\n".toByteArray()))
    }

    @Test
    fun utf8SplitAcrossChunks() {
        val bytes = "Привіт\n".toByteArray(Charsets.UTF_8)
        val d = LogTailDecoder()
        // cut inside the 2-byte 'П'
        assertEquals(emptyList<String>(), d.feed(bytes.copyOfRange(0, 1)))
        assertEquals(listOf("Привіт"), d.feed(bytes.copyOfRange(1, bytes.size)))
    }

    @Test
    fun flushPartialKeepsCutCharacter() {
        val bytes = "\$ ї".toByteArray(Charsets.UTF_8) // 'ї' is 2 bytes
        val d = LogTailDecoder()
        d.feed(bytes.copyOfRange(0, bytes.size - 1))
        assertEquals("\$ ", d.flushPartial())
        assertNull(d.flushPartial())
        d.feed(bytes.copyOfRange(bytes.size - 1, bytes.size))
        assertEquals("ї", d.flushPartial())
    }

    @Test
    fun utf8LengthHelper() {
        val e = "€".toByteArray(Charsets.UTF_8) // 3 bytes
        assertEquals(0, LogTailDecoder.completeUtf8Length(e.copyOfRange(0, 2)))
        assertEquals(3, LogTailDecoder.completeUtf8Length(e))
        assertEquals(1, LogTailDecoder.completeUtf8Length("a".toByteArray()))
    }

    @Test
    fun firstLineStart() {
        val b = "tail-of-line\nnext\n".toByteArray()
        assertEquals(13, LogTailDecoder.firstLineStart(b, b.size))
        assertEquals(-1, LogTailDecoder.firstLineStart("abc".toByteArray(), 3))
    }
}
