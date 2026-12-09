package com.nexonblog.reaniapp

import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object AnissiaClient {

    const val BASE_URL = "https://anissia.net/"

    // 인기 애니 코드 사전 (한글 <-> 영문/로마자)
    private val popularAnimeKoToEn = mapOf(
        "슬라임" to "slime",
        "전생슬" to "that time i got reincarnated as a slime",
        "귀멸" to "kimetsu no yaiba",
        "귀멸의 칼날" to "demon slayer kimetsu no yaiba",
        "주술회전" to "jujutsu kaisen",
        "체인소맨" to "chainsaw man",
        "최애의 아이" to "oshi no ko",
        "장송의 프리렌" to "frieren",
        "프리렌" to "frieren",
        "나 혼자만 레벨업" to "solo leveling",
        "나혼렙" to "solo leveling",
        "던전밥" to "delicious in dungeon",
        "봇치 더 록" to "bocchi the rock",
        "스파이 패밀리" to "spy x family",
        "리제로" to "re zero",
        "무직전생" to "mushoku tensei",
        "원피스" to "one piece",
        "블루 록" to "blue lock",
        "진격의 거인" to "attack on titan",
        "진격거" to "attack on titan",
        "나루토" to "naruto",
        "이누야샤" to "inuyasha",
        "공의 경계" to "kara no kyoukai",
        "월희" to "tsukihime",
        "헌터헌터" to "hunter x hunter",
        "블리치" to "bleach",
        "드래곤볼" to "dragon ball",
        "강철의 연금술사" to "fullmetal alchemist",
        "코드기어스" to "code geass",
        "에반게리온" to "evangelion",
        "소드 아트 온라인" to "sword art online",
        "소아온" to "sword art online",
        "도쿄 리벤저스" to "tokyo revengers",
        "하이큐" to "haikyuu",
        "카구야님은 고백받고 싶어" to "kaguya sama love is war",
        "요스가노소라" to "yosuga no sora",
        "페이트" to "fate stay night",
        "페스나" to "fate stay night",
        "모노가타리" to "monogatari",
        "사카모토 데이즈" to "sakamoto days",
        "단다단" to "dandadan"
    )

    private val popularAnimeEnToKo: Map<String, String> = popularAnimeKoToEn.entries
        .associate { (ko, en) -> en.lowercase(Locale.ROOT) to ko }

    fun lookupPopularEn(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        popularAnimeKoToEn[trimmed]?.let { return it }

        val lower = trimmed.lowercase(Locale.ROOT)
        popularAnimeEnToKo[lower]?.let { return it }

        popularAnimeKoToEn.entries
            .sortedByDescending { it.key.length }
            .forEach { (ko, en) ->
                if (trimmed.contains(ko)) {
                    return trimmed.replace(ko, en).trim()
                }
            }
        return null
    }

    fun lookupPopularKo(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        popularAnimeEnToKo[lower]?.let { return it }
        popularAnimeKoToEn[trimmed]?.let { return trimmed }
        return null
    }

    fun toEnglishSearchQuery(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""

        lookupPopularEn(trimmed)?.let { return it.lowercase(Locale.ROOT) }

        val cleaned = trimmed
            .replace(Regex("[^A-Za-z0-9가-힣\\s:.-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        return cleaned.lowercase(Locale.ROOT)
    }

    /**
     * Gemini API 없이 인기 사전 -> 무료 번역 API(MyMemory) 순으로 검색어/제목을 변환합니다.
     */
    fun resolveFreeTranslationSync(
        rawQuery: String,
        targetLang: String = "en"
    ): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""

        if (targetLang == "en") {
            lookupPopularEn(trimmed)?.let { return it }
        } else {
            lookupPopularKo(trimmed)?.let { return it }
        }

        val hasKorean = trimmed.any { it in '\uAC00'..'\uD7A3' }
        val langPair = if (targetLang == "ko") {
            if (hasKorean) return trimmed else "en|ko"
        } else {
            if (!hasKorean) return trimmed else "ko|en"
        }

        return runCatching {
            val q = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
            val lp = URLEncoder.encode(langPair, StandardCharsets.UTF_8.name())
            val endpoint = "https://api.mymemory.translated.net/get?q=$q&langpair=$lp"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) return@runCatching trimmed
                val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
                    .use { it.readText() }
                val json = JSONObject(body)
                val translated = json.optJSONObject("responseData")
                    ?.optString("translatedText", "")
                    .orEmpty()
                    .trim()
                if (translated.isNotBlank() && !translated.equals("INVALID LANGUAGE PAIR", ignoreCase = true)) {
                    translated
                } else {
                    trimmed
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { trimmed }
    }

    fun buildSearchUrl(queryText: String): String {
        val query = queryText.trim()
        if (query.isBlank()) return BASE_URL
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        return "${BASE_URL}?s=$encoded"
    }

    fun isAnissiaUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { Uri.parse(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return host == "anissia.net" || host.endsWith(".anissia.net")
    }

    fun isSubtitleDownloadUrl(
        url: String?,
        mimeType: String?,
        contentDisposition: String?
    ): Boolean {
        val combined = "${url.orEmpty()} ${mimeType.orEmpty()}${contentDisposition.orEmpty()}"
            .lowercase(Locale.ROOT)
        return combined.contains(".ass") ||
            combined.contains(".srt") ||
            combined.contains(".smi") ||
            combined.contains(".zip") ||
            combined.contains("attachment") ||
            combined.contains("subtitle") ||
            combined.contains("anissia.net/sub") ||
            combined.contains("download")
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
