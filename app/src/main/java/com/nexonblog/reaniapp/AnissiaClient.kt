package com.nexonblog.reaniapp

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object AnissiaClient {

    const val BASE_URL = "https://anissia.net/"
    private const val API_BASE = "https://api.anissia.net"

    private val popularAnimeKoToEn = mapOf(
        "슬라임" to "slime",
        "전생슬" to "that time i got reincarnated as a slime",
        "귀멸" to "kimetsu no yaiba",
        "귀멸의 칼날" to "demon slayer",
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
        "카구야님은 고백받고 싶어" to "kaguya sama",
        "요스가노소라" to "yosuga no sora",
        "페이트" to "fate stay night",
        "페스나" to "fate stay night",
        "모노가타리" to "monogatari",
        "사카모토 데이즈" to "sakamoto days",
        "단다단" to "dandadan"
    )

    private val popularAnimeEnToKo: Map<String, String> = popularAnimeKoToEn.entries
        .associate { (ko, en) -> en.lowercase(Locale.ROOT) to ko }

    fun hasKorean(text: String): Boolean {
        return text.any { it in '\uAC00'..'\uD7A3' }
    }

    fun isCompleteKoreanQuery(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 2) return false
        return trimmed.none { it in '\u3131'..'\u318E' }
    }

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

    fun findJapaneseTitleFromAnissiaApiSync(koreanQuery: String): String? {
        val clean = koreanQuery.trim()
        if (!isCompleteKoreanQuery(clean)) return null
        val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
        val urls = listOf(
            "$API_BASE/anime/list?q=$encoded",
            "$API_BASE/anime/list?page=0&q=$encoded"
        )
        for (endpoint in urls) {
            val found = runCatching {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3500
                    readTimeout = 4500
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Referer", "${BASE_URL}anime")
                }
                try {
                    if (conn.responseCode !in 200..299) return@runCatching null
                    val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
                        .use { it.readText() }
                        .trim()
                    val arr: JSONArray = when {
                        body.startsWith("[") -> JSONArray(body)
                        body.startsWith("{") -> {
                            val obj = JSONObject(body)
                            obj.optJSONArray("content")
                                ?: obj.optJSONArray("list")
                                ?: obj.optJSONArray("data")
                                ?: return@runCatching null
                        }
                        else -> return@runCatching null
                    }
                    val normQ = clean.replace(" ", "").lowercase(Locale.ROOT)
                    var fallbackJp: String? = null
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val subj = item.optString("subject", item.optString("title", "")).trim()
                        val jp = item.optString("originalSubject", item.optString("originalTitle", "")).trim()
                        if (jp.isBlank()) continue
                        val normSubj = subj.replace(" ", "").lowercase(Locale.ROOT)
                        if (normSubj == normQ) return@runCatching jp
                        if (fallbackJp == null && normSubj.contains(normQ)) fallbackJp = jp
                    }
                    fallbackJp
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (!found.isNullOrBlank()) return found
        }
        return null
    }

    fun resolveEnglishTitleForSiteSync(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""
        if (!hasKorean(trimmed)) return trimmed
        if (!isCompleteKoreanQuery(trimmed)) return trimmed

        lookupPopularEn(trimmed)?.let { return it }

        val jpTitle = findJapaneseTitleFromAnissiaApiSync(trimmed)
        if (!jpTitle.isNullOrBlank()) {
            queryAniListEnglishTitle(jpTitle)?.let { return it }
            val jaEn = translateFreeSync(jpTitle, "ja|en")
            if (jaEn.isNotBlank() && !hasKorean(jaEn)) return jaEn
        }

        val koEn = translateFreeSync(trimmed, "ko|en")
        if (koEn.isNotBlank() && !hasKorean(koEn)) {
            queryAniListEnglishTitle(koEn)?.let { return it }
            return koEn
        }

        return queryAniListEnglishTitle(trimmed) ?: trimmed
    }

    private fun queryAniListEnglishTitle(searchSeed: String): String? {
        val cleanSeed = searchSeed.trim()
        if (cleanSeed.length < 2) return null
        return runCatching {
            val conn = (URL("https://graphql.anilist.co").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4500
                readTimeout = 6000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }
            val query = """
                query (${'$'}search: String) {
                  Media(search: ${'$'}search, type: ANIME, sort: POPULARITY_DESC) {
                    title {
                      english
                      romaji
                    }
                  }
                }
            """.trimIndent()
            val payload = JSONObject().apply {
                put("query", query)
                put("variables", JSONObject().put("search", cleanSeed))
            }
            try {
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }
                if (conn.responseCode !in 200..299) return@runCatching null
                val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
                    .use { it.readText() }
                val titleObj = JSONObject(body)
                    .optJSONObject("data")
                    ?.optJSONObject("Media")
                    ?.optJSONObject("title")
                    ?: return@runCatching null
                val eng = titleObj.optString("english", "").trim()
                val rom = titleObj.optString("romaji", "").trim()
                when {
                    eng.isNotBlank() && eng != "null" -> eng
                    rom.isNotBlank() && rom != "null" -> rom
                    else -> null
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun translateFreeSync(text: String, langPair: String): String {
        return runCatching {
            val q = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
            val lp = URLEncoder.encode(langPair, StandardCharsets.UTF_8.name())
            val endpoint = "https://api.mymemory.translated.net/get?q=$q&langpair=$lp"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 6500
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching text
                val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
                    .use { it.readText() }
                val json = JSONObject(body)
                val translated = json.optJSONObject("responseData")
                    ?.optString("translatedText", "")
                    .orEmpty()
                    .trim()
                if (translated.isNotBlank() &&
                    !translated.equals("INVALID LANGUAGE PAIR", ignoreCase = true)
                ) {
                    translated
                } else {
                    text
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { text }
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
        val combined = "${url.orEmpty()} ${mimeType.orEmpty()} ${contentDisposition.orEmpty()}"
            .lowercase(Locale.ROOT)
        return combined.contains(".ass") ||
            combined.contains(".srt") ||
            combined.contains(".smi") ||
            combined.contains(".vtt") ||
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
