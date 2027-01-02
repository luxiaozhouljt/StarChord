package com.starchord.app.core.text

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/**
 * 分段修复标签中被当成 Latin-1 / Windows-1252 的字节，再检查被当成 GBK 的 UTF-8。
 * 只接受通过字节区间和文字类别检查的结果，避免改动普通的西文重音与中日韩文字。
 */
object MojibakeRepair {

    private val gb18030: Charset = Charset.forName("GB18030")
    private val big5: Charset = Charset.forName("Big5")
    private val shiftJis: Charset = Charset.forName("Shift_JIS")
    private val korean: Charset = runCatching { Charset.forName("x-windows-949") }
        .getOrElse { Charset.forName("EUC-KR") }

    // Reverse map for Windows-1252 0x80..0x9F characters in case an upstream parser mapped raw bytes via CP1252
    private val cp1252ToByte: Map<Char, Int> = mapOf(
        '\u20AC' to 0x80, '\u201A' to 0x82, '\u0192' to 0x83, '\u201E' to 0x84,
        '\u2026' to 0x85, '\u2020' to 0x86, '\u2021' to 0x87, '\u02C6' to 0x88,
        '\u2030' to 0x89, '\u0160' to 0x8A, '\u2039' to 0x8B, '\u0152' to 0x8C,
        '\u017D' to 0x8E, '\u2018' to 0x91, '\u2019' to 0x92, '\u201C' to 0x93,
        '\u201D' to 0x94, '\u2022' to 0x95, '\u2013' to 0x96, '\u2014' to 0x97,
        '\u02DC' to 0x98, '\u2122' to 0x99, '\u0161' to 0x9A, '\u203A' to 0x9B,
        '\u0153' to 0x9C, '\u017E' to 0x9E, '\u0178' to 0x9F
    )

    fun fixGbkMojibake(raw: String): String {
        if (raw.length >= 2) {
            for (ch in raw) if (ch.code >= 0x80) return repairNonAscii(raw)
        }
        return raw
    }

    private fun repairNonAscii(raw: String): String {
        val text = raw.repairRuns(::singleByte, ::singleByte, ::repairSingleByte)
        return text.repairRuns(::isCjkIdeograph, { isCjkIdeograph(it) || isAllowedEastAsianPunctuation(it) }) { run, _ ->
            repairUtf8AsGbk(run)
        }
    }

    // Only copy the text when a segment actually changes. Most tags are already correct.
    private inline fun String.repairRuns(
        starts: (Char) -> Boolean,
        includes: (Char) -> Boolean,
        repair: (String, Int) -> String?
    ): String {
        var out: StringBuilder? = null
        var copied = 0
        var end = 0
        while (end < length) {
            val start = end++
            if (!starts(this[start])) continue
            var high = if (this[start].code >= 0x80) 1 else 0
            while (end < length && includes(this[end])) {
                if (this[end++].code >= 0x80) high++
            }
            if (high < 2) continue
            val fixed = repair(substring(start, end), high) ?: continue
            if (out == null) out = StringBuilder(length)
            out.append(this, copied, start).append(fixed)
            copied = end
        }
        return out?.append(this, copied, length)?.toString() ?: this
    }

    private fun singleByte(ch: Char) = ch.code <= 0xFF || (ch.code <= 0x2122 && ch in cp1252ToByte)

    private fun repairSingleByte(segment: String, high: Int): String? {
        val bytes = ByteArray(segment.length) { i ->
            val ch = segment[i]
            if (ch.code <= 0xFF) ch.code.toByte() else cp1252ToByte.getValue(ch).toByte()
        }
        fun decode(charset: Charset, ratio: Int = 2) =
            decodeIfValidEastAsian(bytes, charset, segment, ratio, high)

        decode(Charsets.UTF_8, 3)?.let { return it }
        if (!hasDoubleBytePair(bytes)) return null

        // Preserve tie order. Korean only applies when none of the first three scores is positive.
        val gb = decode(gb18030)
        val gbScore = if (gb == null) 0 else scoreGb18030(bytes)
        val traditional = decode(big5)
        val big5Score = if (traditional == null) 0 else scoreBig5(bytes)
        val japanese = decode(shiftJis)
        val sjisScore = japanese?.let(::scoreShiftJis) ?: 0
        return when (maxOf(0, gbScore, big5Score, sjisScore)) {
            0 -> decode(korean)?.takeIf { text -> text.any { it.code in 0xAC00..0xD7AF } }
            gbScore -> gb
            big5Score -> traditional
            else -> japanese
        }
    }

    private fun repairUtf8AsGbk(run: String): String? {
        if (run.length < 3) return null
        val bytes = run.toByteArray(gb18030)
        // The accepted output consists entirely of non-ASCII BMP characters. Reject common
        // impossible UTF-8 prefixes without throwing a decoder exception on each genuine title.
        if (bytes[0].unsigned() !in 0xC2..0xEF || bytes[1].unsigned() !in 0x80..0xBF) return null
        val decoded = bytes.toString(Charsets.UTF_8)
        if (decoded.length !in 2 until run.length) return null
        var scripts = 0
        for (ch in decoded) {
            when {
                isEastAsianScript(ch) -> scripts++
                !isAllowedEastAsianPunctuation(ch) -> return null // includes ASCII '?' and U+FFFD
            }
        }
        return decoded.takeIf { scripts >= 2 }
    }

    private fun Byte.unsigned() = toInt() and 0xFF

    private inline fun ByteArray.scorePairs(score: (Int, Int) -> Int): Int {
        var total = 0
        var i = 0
        while (i < lastIndex) {
            val lead = this[i++].unsigned()
            if (lead >= 0x80) total += score(lead, this[i++].unsigned())
        }
        return total
    }

    private fun scoreGb18030(bytes: ByteArray) = bytes.scorePairs { lead, trail ->
        when {
            lead == 0xA9 && trail == 0x60 -> 4
            trail !in 0xA1..0xFE -> -1
            lead in 0xB0..0xD7 || lead in 0xA4..0xA5 -> 4
            lead in 0xD8..0xF7 || lead in 0xA1..0xA3 -> 2
            else -> -1
        }
    }

    private fun scoreBig5(bytes: ByteArray) = bytes.scorePairs { lead, trail ->
        when {
            lead in 0xA4..0xC6 && trail in 0x40..0x7E -> 4
            lead in 0xA4..0xC6 && trail in 0xA1..0xFE -> 3
            lead in 0xA1..0xA3 && (trail in 0x40..0x7E || trail in 0xA1..0xFE) -> 2
            else -> -1
        }
    }

    private fun scoreShiftJis(decoded: String): Int {
        var score = 0
        for (ch in decoded) {
            val c = ch.code
            when {
                c in 0x3040..0x30FF -> score += 4 // Fullwidth Hiragana / Katakana / ー
                c in 0x4E00..0x9FFF -> score += 2 // Kanji
                c in 0xFF61..0xFF9F -> score -= 4 // Halfwidth Katakana (typical GB2312-as-SJIS artifact)
            }
        }
        return score
    }

    private fun hasDoubleBytePair(bytes: ByteArray): Boolean {
        for (i in 0 until bytes.lastIndex) {
            val lead = bytes[i].unsigned()
            val trail = bytes[i + 1].unsigned()
            if (lead in 0x81..0xFE && trail in 0xA1..0xFE) return true
            if (lead in 0xA1..0xF9 && trail in 0x40..0x7E) return true
            if ((lead in 0x81..0x9F || lead in 0xE0..0xFC) && trail in 0x80..0xFC) return true
        }
        return false
    }

    private fun decodeIfValidEastAsian(
        bytes: ByteArray,
        charset: Charset,
        raw: String,
        minCharsRatioBytes: Int,
        highByteCount: Int
    ): String? {
        val decoded = try {
            charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            return null
        }

        if (decoded.isEmpty() || decoded == raw) return null

        var scriptCount = 0
        var punctCount = 0
        for (ch in decoded) {
            val code = ch.code
            if (code < 0x80) {
                if (code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') return null
                continue
            }
            when {
                isEastAsianScript(ch) -> scriptCount++
                isAllowedEastAsianPunctuation(ch) -> punctCount++
                else -> return null
            }
        }

        if (scriptCount == 0) return null
        val decodedNonAscii = scriptCount + punctCount
        if (decodedNonAscii * minCharsRatioBytes < highByteCount) return null
        return decoded
    }

    private fun isCjkIdeograph(ch: Char): Boolean {
        val c = ch.code
        return c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF
    }

    private fun isEastAsianScript(ch: Char): Boolean {
        val c = ch.code
        return isCjkIdeograph(ch) ||
            c in 0x3040..0x309F || // Japanese Hiragana
            c in 0x30A0..0x30FF || // Japanese Katakana (includes ー U+30FC, ・ U+30FB)
            c in 0xAC00..0xD7AF    // Korean Hangul Syllables
    }

    private fun isAllowedEastAsianPunctuation(ch: Char): Boolean {
        val c = ch.code
        return c in 0x3000..0x303F || // CJK Symbols and Punctuation (、。〈〉《》「」【】〜)
            c in 0xFF00..0xFFEF ||    // Fullwidth ASCII & punctuation (，。！？（）～) & halfwidth kana
            ch == '‐' || ch == '–' || ch == '—' || ch == '…' || ch == '·' ||
            ch == '‘' || ch == '’' || ch == '“' || ch == '”' ||
            ch == '°' || ch == '×' || ch == '÷' || ch == '±' ||
            ch == '☆' || ch == '★' || ch == '♪' || ch == '♫' || ch == '♡' || ch == '♥'
    }
}
