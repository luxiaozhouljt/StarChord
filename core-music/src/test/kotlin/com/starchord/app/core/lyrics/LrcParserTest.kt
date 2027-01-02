package com.starchord.app.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class LrcParserTest {

    @Test
    fun `parses UTF-8 BOM, metadata tags, offset, and strips non-lyric tags`() {
        val raw = "\uFEFF[ti:Aria]\n[ar:J. S. Bach]\n[al:Goldberg Variations]\n[by:VinylHiFi]\n[offset:500]\n[00:01.00]First line\n[00:05.250]Second line"
        val parsed = LrcParser.parse(raw)

        assertEquals("Aria", parsed.title)
        assertEquals("J. S. Bach", parsed.artist)
        assertEquals("Goldberg Variations", parsed.album)
        assertEquals(500L, parsed.offsetMs)
        assertEquals(2, parsed.lines.size)
        assertEquals(1_500L, parsed.lines[0].timeMs)
        assertEquals("First line", parsed.lines[0].primaryText)
        assertEquals(5_750L, parsed.lines[1].timeMs)
    }

    @Test
    fun `decodes UTF-8 BOM and falls back cleanly to GBK bytes`() {
        val utf8Bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "[00:02.00]黑胶沉浸之声".toByteArray(Charsets.UTF_8)
        assertEquals("[00:02.00]黑胶沉浸之声", LrcParser.decodeBytes(utf8Bytes))

        val gbkText = "[00:03.50]清晨的微风轻拂山谷"
        val gbkBytes = gbkText.toByteArray(Charset.forName("GBK"))
        assertEquals(gbkText, LrcParser.decodeBytes(gbkBytes))
    }

    @Test
    fun `expands multiple timestamps on a single line and sorts out-of-order entries`() {
        val raw = """
            [01:20.00]Outro line
            [00:12.34][00:45.67]Repeated chorus
            [00:05:10]Intro line
        """.trimIndent()

        val parsed = LrcParser.parse(raw)
        assertEquals(4, parsed.lines.size)
        assertEquals(5_100L, parsed.lines[0].timeMs)
        assertEquals("Intro line", parsed.lines[0].primaryText)
        assertEquals(12_340L, parsed.lines[1].timeMs)
        assertEquals("Repeated chorus", parsed.lines[1].primaryText)
        assertEquals(45_670L, parsed.lines[2].timeMs)
        assertEquals("Repeated chorus", parsed.lines[2].primaryText)
        assertEquals(80_000L, parsed.lines[3].timeMs)
        assertEquals("Outro line", parsed.lines[3].primaryText)
    }

    @Test
    fun `merges same-timestamp bilingual lines and ignores exact duplicates`() {
        val raw = """
            [00:10.00]Morning light over the fjords
            [00:10.00]晨光洒落在北欧峡湾之上
            [00:10.00]Morning light over the fjords
            [00:22.00]Single language line
        """.trimIndent()

        val parsed = LrcParser.parse(raw)
        assertEquals(2, parsed.lines.size)
        assertEquals("Morning light over the fjords", parsed.lines[0].primaryText)
        assertEquals("晨光洒落在北欧峡湾之上", parsed.lines[0].secondaryText)
        assertEquals("Single language line", parsed.lines[1].primaryText)
        assertNull(parsed.lines[1].secondaryText)
    }

    @Test
    fun `handles malformed lines, negative offset clamping, and binary search lookup`() {
        val raw = """
            [offset:-5000]
            [broken tag without time]
            [00:02.00]Clamped to zero
            [00:10]Whole second tag
            [00:20.5]Single fraction digit
            [00:30.00]
        """.trimIndent()

        val parsed = LrcParser.parse(raw)
        assertEquals(3, parsed.lines.size)
        assertEquals(0L, parsed.lines[0].timeMs)
        assertEquals(5_000L, parsed.lines[1].timeMs)
        assertEquals(15_500L, parsed.lines[2].timeMs)

        assertEquals(-1, LrcParser.findActiveLineIndex(emptyList(), 1_000L))
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 0L))
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 4_999L))
        assertEquals(1, LrcParser.findActiveLineIndex(parsed.lines, 5_000L))
        assertEquals(2, LrcParser.findActiveLineIndex(parsed.lines, 99_999L))

        val offsetList = LrcParser.parse("[00:10.00]Start").lines
        assertEquals(-1, LrcParser.findActiveLineIndex(offsetList, 9_999L))
        assertTrue(LrcParser.parse("   ").isEmpty)
    }
}
