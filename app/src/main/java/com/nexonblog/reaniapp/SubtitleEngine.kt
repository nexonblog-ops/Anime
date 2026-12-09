package com.nexonblog.reaniapp

import android.text.Html
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min

class SubtitleEngine {

    enum class SubLang {
        EN_MAIN,
        JA_SUB,
        ZH_SUB,
        KO,
        OTHER
    }

    data class Cue(
        val index: Int,
        val startMs: Long,
        val endMs: Long,
        val text: String
    )

    data class SubtitleTrack(
        val title: String,
        val language: SubLang,
        val cues: List<Cue>
    )

    data class DisplaySettings(
        val enabled: Boolean = true,
        val syncOffsetMs: Long = 0L,
        val fontSizeSp: Float = 18f,
        val bottomMarginDp: Int = 48
    )

    private val defaultSettings = DisplaySettings()
    var settings: DisplaySettings = defaultSettings
        private set

    fun setEnabled(enabled: Boolean) {
        settings = settings.copy(enabled = enabled)
    }

    fun adjustSync(deltaMs: Long) {
        settings = settings.copy(syncOffsetMs = settings.syncOffsetMs + deltaMs)
    }

    fun adjustFontSize(deltaSp: Float) {
        val next = min(36f, max(12f, settings.fontSizeSp + deltaSp))
        settings = settings.copy(fontSizeSp = next)
    }

    fun adjustBottomMargin(deltaDp: Int) {
        val next = min(240, max(12, settings.bottomMarginDp + deltaDp))
        settings = settings.copy(bottomMarginDp = next)
    }

    fun resetSyncSizePosition() {
        settings = settings.copy(
            syncOffsetMs = defaultSettings.syncOffsetMs,
            fontSizeSp = defaultSettings.fontSizeSp,
            bottomMarginDp = defaultSettings.bottomMarginDp
        )
    }

    fun detectLanguage(nameOrContent: String): SubLang {
        val lower = nameOrContent.lowercase(Locale.ROOT)
        if (lower.contains("kor") || lower.contains("korean") || Regex("[가-힣]").containsMatchIn(nameOrContent)) {
            return SubLang.KO
        }
        if (lower.contains("eng") || lower.contains("english") || lower.endsWith(".en.ass") || lower.endsWith(".en.srt")) {
            return SubLang.EN_MAIN
        }
        if (lower.contains("jpn") || lower.contains("japanese") || Regex("[ぁ-んァ-ン]").containsMatchIn(nameOrContent)) {
            return SubLang.JA_SUB
        }
        if (lower.contains("chi") || lower.contains("zho") || lower.contains("chinese")) {
            return SubLang.ZH_SUB
        }
        return SubLang.OTHER
    }

    fun selectTrackForTranslation(tracks: List<SubtitleTrack>): SubtitleTrack? {
        if (tracks.isEmpty()) return null
        tracks.firstOrNull { it.language == SubLang.EN_MAIN && it.cues.isNotEmpty() }?.let { return it }
        tracks.firstOrNull {
            (it.language == SubLang.JA_SUB || it.language == SubLang.ZH_SUB) && it.cues.isNotEmpty()
        }?.let { return it }
        return null
    }

    fun parseBytesInMemory(bytes: ByteArray, hintName: String? = null): SubtitleTrack? {
        val name = hintName.orEmpty().lowercase(Locale.ROOT)
        val isZip = name.endsWith(".zip") ||
            (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())

        if (isZip) {
            return parseZipInMemory(bytes)
        }

        val text = decodeTextBytes(bytes)
        val lang = detectLanguage("$name\n${text.take(300)}")
        val cues = parseSubtitleText(text, name)
        if (cues.isEmpty()) return null

        return SubtitleTrack(
            title = hintName?.substringAfterLast('/') ?: "Subtitle",
            language = lang,
            cues = cues
        )
    }

    private fun parseZipInMemory(zipBytes: ByteArray): SubtitleTrack? {
        val candidates = mutableListOf<SubtitleTrack>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val entryName = entry.name.lowercase(Locale.ROOT)
                    if (entryName.endsWith(".ass") || entryName.endsWith(".srt") || entryName.endsWith(".smi")) {
                        val entryBytes = zis.readBytes()
                        val decoded = decodeTextBytes(entryBytes)
                        val cues = parseSubtitleText(decoded, entryName)
                        if (cues.isNotEmpty()) {
                            candidates.add(
                                SubtitleTrack(
                                    title = entry.name.substringAfterLast('/'),
                                    language = detectLanguage("${entry.name}\n${decoded.take(300)}"),
                                    cues = cues
                                )
                            )
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (candidates.isEmpty()) return null
        return selectTrackForTranslation(candidates) ?: candidates.first()
    }

    fun parseSubtitleText(rawContent: String, hintName: String = ""): List<Cue> {
        val normalized = rawContent.replace("\r\n", "\n").replace("\r", "\n").trim()
        if (normalized.isEmpty()) return emptyList()

        val lowerName = hintName.lowercase(Locale.ROOT)
        return when {
            lowerName.endsWith(".ass") || normalized.contains("[Events]") -> parseAss(normalized)
            lowerName.endsWith(".smi") || normalized.contains("<sync", ignoreCase = true) -> parseSmi(normalized)
            else -> parseSrt(normalized)
        }
    }

    private fun parseSrt(content: String): List<Cue> {
        val blocks = content.split(Regex("\n\\s*\n"))
        val result = mutableListOf<Cue>()
        var seq = 1

        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) continue

            val timeLineIndex = lines.indexOfFirst { it.contains("-->") }
            if (timeLineIndex == -1) continue

            val parts = lines[timeLineIndex].split("-->")
            if (parts.size < 2) continue

            val startMs = parseSrtTime(parts[0].trim()) ?: continue
            val endMs = parseSrtTime(parts[1].trim().substringBefore(" ")) ?: continue
            val body = lines.drop(timeLineIndex + 1).joinToString("\n")
            val cleaned = cleanSubtitleText(body)
            if (cleaned.isNotBlank()) {
                result.add(Cue(seq++, startMs, max(startMs + 500L, endMs), cleaned))
            }
        }
        return result
    }

    private fun parseAss(content: String): List<Cue> {
        val result = mutableListOf<Cue>()
        var seq = 1

        for (line in content.lines()) {
            if (!line.startsWith("Dialogue:")) continue
            val payload = line.removePrefix("Dialogue:").trim()
            val fields = payload.split(",", limit = 10)
            if (fields.size < 10) continue

            val startMs = parseAssTime(fields[1].trim()) ?: continue
            val endMs = parseAssTime(fields[2].trim()) ?: continue
            val rawText = fields[9]
                .replace(Regex("\\{[^}]*\\}"), "")
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
            val cleaned = cleanSubtitleText(rawText)
            if (cleaned.isNotBlank()) {
                result.add(Cue(seq++, startMs, max(startMs + 500L, endMs), cleaned))
            }
        }
        return result
    }

    private fun parseSmi(content: String): List<Cue> {
        val syncMatches = Regex("(?is)<sync[^>]*start\\s*=\\s*\"?(\\d+)\"?[^>]*>")
            .findAll(content)
            .toList()
        if (syncMatches.isEmpty()) return emptyList()

        val result = mutableListOf<Cue>()
        var seq = 1

        for (i in syncMatches.indices) {
            val currentMatch = syncMatches[i]
            val startMs = currentMatch.groupValues[1].toLongOrNull() ?: continue
            val bodyStart = currentMatch.range.last + 1
            val bodyEnd = syncMatches.getOrNull(i + 1)?.range?.first
                ?: content.indexOf("</body>", startIndex = bodyStart, ignoreCase = true)
                    .takeIf { it >= bodyStart }
                ?: content.length

            val nextStart = syncMatches.getOrNull(i + 1)?.groupValues?.get(1)?.toLongOrNull()
            val endMs = nextStart?.let { max(startMs + 400L, it - 10L) } ?: (startMs + 2500L)

            val rawBody = if (bodyEnd > bodyStart) {
                content.substring(bodyStart, bodyEnd)
            } else {
                ""
            }
            val cleaned = cleanSubtitleText(
                rawBody.replace(Regex("(?i)<br\\s*/?>"), "\n")
            )
            if (cleaned.isNotBlank()) {
                result.add(Cue(seq++, startMs, endMs, cleaned))
            }
        }
        return result
    }

    private fun cleanSubtitleText(text: String): String {
        val stripped = Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString()
        return stripped
            .replace("\u00A0", " ")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    private fun parseSrtTime(value: String): Long? {
        val m = Regex("(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})").find(value) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: return null
        val minVal = m.groupValues[2].toLongOrNull() ?: return null
        val sec = m.groupValues[3].toLongOrNull() ?: return null
        val ms = m.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: return null
        return (((h * 60 + minVal) * 60) + sec) * 1000 + ms
    }

    private fun parseAssTime(value: String): Long? {
        val m = Regex("(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{1,2})").find(value) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: return null
        val minVal = m.groupValues[2].toLongOrNull() ?: return null
        val sec = m.groupValues[3].toLongOrNull() ?: return null
        val cs = m.groupValues[4].padEnd(2, '0').take(2).toLongOrNull() ?: return null
        return (((h * 60 + minVal) * 60) + sec) * 1000 + cs * 10
    }

    private fun decodeTextBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        val utf8 = String(bytes, StandardCharsets.UTF_8)
        if (!utf8.contains('\uFFFD')) {
            return utf8
        }
        val cp949 = runCatching { String(bytes, Charset.forName("CP949")) }.getOrNull()
        return cp949 ?: utf8
    }

    fun getActiveCueText(cues: List<Cue>, playbackPositionMs: Long): String? {
        if (!settings.enabled || cues.isEmpty()) return null
        val adjustedMs = playbackPositionMs + settings.syncOffsetMs
        return cues.firstOrNull { adjustedMs in it.startMs..it.endMs }?.text
    }
}
