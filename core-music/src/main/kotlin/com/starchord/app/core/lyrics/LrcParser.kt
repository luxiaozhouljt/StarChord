package com.starchord.app.core.lyrics

import com.starchord.app.core.model.LyricLine
import com.starchord.app.core.model.ParsedLyrics
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

object LrcParser {

    private val timestampRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val metadataTagRegex = Regex("""^\[(ti|ar|al|by|offset|re|ve):(.*)]$""", RegexOption.IGNORE_CASE)

    /**
     * Decodes raw .lrc file bytes with UTF-8 BOM stripping and strict UTF-8 validation,
     * falling back cleanly to GB18030 (superset of GBK) when non-UTF-8 Chinese encodings appear.
     */
    fun decodeBytes(rawBytes: ByteArray): String {
        if (rawBytes.isEmpty()) return ""
        val hasUtf8Bom = rawBytes.size >= 3 &&
            rawBytes[0] == 0xEF.toByte() &&
            rawBytes[1] == 0xBB.toByte() &&
            rawBytes[2] == 0xBF.toByte()

        val payload = if (hasUtf8Bom) rawBytes.copyOfRange(3, rawBytes.size) else rawBytes

        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        return try {
            utf8Decoder.decode(ByteBuffer.wrap(payload)).toString()
        } catch (_: CharacterCodingException) {
            val gbkCharset = runCatching { Charset.forName("GB18030") }
                .getOrElse { Charset.forName("GBK") }
            String(payload, gbkCharset)
        }.removePrefix("\uFEFF")
    }

    /**
     * Parses LRC text supporting:
     * - UTF-8 BOM stripping
     * - Metadata tag extraction & stripping ([ti:], [ar:], [al:], [by:], [offset:])
     * - Multiple timestamps per line ([00:12.34][01:23.45]Line)
     * - Centisecond (.xx), millisecond (.xxx), colon (:xx), and whole-second timestamps
     * - Out-of-order timestamp sorting
     * - Same-timestamp bilingual translation auto-merge
     */
    fun parse(rawText: String): ParsedLyrics {
        if (rawText.isBlank()) return ParsedLyrics()

        val cleaned = rawText.removePrefix("\uFEFF")
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var offsetMs = 0L

        val rawEntries = mutableListOf<RawTimedEntry>()
        var lineOrder = 0

        cleaned.lineSequence().forEach { originalLine ->
            val trimmed = originalLine.trim()
            if (trimmed.isEmpty()) return@forEach

            val timeMatches = timestampRegex.findAll(trimmed).toList()
            if (timeMatches.isEmpty()) {
                val metaMatch = metadataTagRegex.matchEntire(trimmed)
                if (metaMatch != null) {
                    val key = metaMatch.groupValues[1].lowercase()
                    val value = metaMatch.groupValues[2].trim()
                    when (key) {
                        "ti" -> if (value.isNotEmpty()) title = value
                        "ar" -> if (value.isNotEmpty()) artist = value
                        "al" -> if (value.isNotEmpty()) album = value
                        "offset" -> offsetMs = value.toLongOrNull() ?: offsetMs
                    }
                }
                return@forEach
            }

            // Remove all timestamp tags from the line; also strip stray inline metadata tags if any.
            val lyricText = timestampRegex.replace(trimmed, "").trim()
            if (lyricText.isEmpty()) return@forEach

            for (match in timeMatches) {
                val minutes = match.groupValues[1].toLongOrNull() ?: continue
                val seconds = match.groupValues[2].toLongOrNull() ?: continue
                val fractionRaw = match.groupValues[3]
                val millis = when (fractionRaw.length) {
                    0 -> 0L
                    1 -> (fractionRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fractionRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fractionRaw.take(3).toLongOrNull() ?: 0L
                }
                val baseTimeMs = minutes * 60_000L + seconds * 1_000L + millis
                rawEntries += RawTimedEntry(
                    baseTimeMs = baseTimeMs,
                    text = lyricText,
                    order = lineOrder++
                )
            }
        }

        if (rawEntries.isEmpty()) {
            return ParsedLyrics(
                title = title,
                artist = artist,
                album = album,
                offsetMs = offsetMs,
                lines = emptyList()
            )
        }

        val sorted = rawEntries
            .map { entry ->
                entry.copy(baseTimeMs = (entry.baseTimeMs + offsetMs).coerceAtLeast(0L))
            }
            .sortedWith(compareBy<RawTimedEntry> { it.baseTimeMs }.thenBy { it.order })

        // Group same-timestamp lines for bilingual translation merging
        val mergedLines = mutableListOf<LyricLine>()
        var idx = 0
        while (idx < sorted.size) {
            val timeMs = sorted[idx].baseTimeMs
            val groupTexts = mutableListOf<String>()
            while (idx < sorted.size && sorted[idx].baseTimeMs == timeMs) {
                val candidate = sorted[idx].text
                if (groupTexts.none { it == candidate }) {
                    groupTexts += candidate
                }
                idx++
            }
            if (groupTexts.isNotEmpty()) {
                val primary = groupTexts.first()
                val secondary = when {
                    groupTexts.size == 1 -> null
                    groupTexts.size == 2 -> groupTexts[1]
                    else -> groupTexts.drop(1).joinToString(" / ")
                }
                mergedLines += LyricLine(
                    timeMs = timeMs,
                    primaryText = primary,
                    secondaryText = secondary
                )
            }
        }

        return ParsedLyrics(
            title = title,
            artist = artist,
            album = album,
            offsetMs = offsetMs,
            lines = mergedLines
        )
    }

    /**
     * Binary search for the active lyric line at [positionMs].
     * Returns -1 if [lines] is empty or [positionMs] is before the first timestamp.
     */
    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines.first().timeMs) return -1
        var low = 0
        var high = lines.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    private data class RawTimedEntry(
        val baseTimeMs: Long,
        val text: String,
        val order: Int
    )
}
