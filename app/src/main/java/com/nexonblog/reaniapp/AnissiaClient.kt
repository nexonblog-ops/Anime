package com.nexonblog.reaniapp

import android.net.Uri
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object AnissiaClient {

    const val BASE_URL = "https://anissia.net/"

    private val koreanToEnglishDict = mapOf(
        "슬라임" to "slime",
        "전생슬" to "slime",
        "귀멸" to "kimetsu no yaiba",
        "귀멸의 칼날" to "kimetsu no yaiba",
        "주술회전" to "jujutsu kaisen",
        "체인소맨" to "chainsaw man",
        "최애의 아이" to "oshi no ko",
        "장송의 프리렌" to "frieren",
        "나 혼자만 레벨업" to "solo leveling",
        "던전밥" to "delicious in dungeon",
        "봇치 더 록" to "bocchi the rock",
        "스파이 패밀리" to "spy x family",
        "리제로" to "re zero",
        "무직전생" to "mushoku tensei",
        "원피스" to "one piece",
        "블루 록" to "blue lock",
        "진격의 거인" to "attack on titan",
        "공의 경계" to "kara no kyoukai",
        "월희" to "tsukihime"
    )

    fun toEnglishSearchQuery(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""

        koreanToEnglishDict[trimmed]?.let { return it }

        var converted = trimmed
        koreanToEnglishDict.entries
            .sortedByDescending { it.key.length }
            .forEach { (ko, en) ->
                if (converted.contains(ko)) {
                    converted = converted.replace(ko, " $en ")
                }
            }

        val cleaned = converted
            .replace(Regex("[^A-Za-z0-9가-힣\\s:.-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        return cleaned.lowercase(Locale.ROOT)
    }

    fun buildSearchUrl(rawQuery: String): String {
        val query = toEnglishSearchQuery(rawQuery)
        if (query.isBlank()) return BASE_URL
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        return "${BASE_URL}?s=$encoded"
    }

    fun isAnissiaUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { Uri.parse(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return host == "anissia.net" || host.endsWith(".anissia.net")
    }

    fun isSubtitleDownloadUrl(url: String?, mimeType: String?, contentDisposition: String?): Boolean {
        val combined = "${url.orEmpty()} ${mimeType.orEmpty()}${contentDisposition.orEmpty()}".lowercase(Locale.ROOT)
        return combined.endsWith(".ass") ||
            combined.endsWith(".srt") ||
            combined.endsWith(".smi") ||
            combined.endsWith(".zip") ||
            combined.contains(".ass") ||
            combined.contains(".srt") ||
            combined.contains(".smi") ||
            combined.contains(".zip") ||
            combined.contains("subtitle") ||
            combined.contains("anissia.net/sub")
    }

    fun parseDownloadedBytes(
        bytes: ByteArray,
        fileNameOrUrl: String?,
        parser: SubtitleEngine
    ): SubtitleEngine.SubtitleTrack? {
        if (bytes.isEmpty()) return null
        return parser.parseBytesInMemory(bytes, fileNameOrUrl)
    }
}
