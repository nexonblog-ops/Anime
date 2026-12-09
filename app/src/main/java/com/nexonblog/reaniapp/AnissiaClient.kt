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
import java.util.concurrent.ConcurrentHashMap

object AnissiaClient {

    const val BASE_URL = "https://anissia.net/"
    private const val API_BASE = "https://api.anissia.net"
    private val titleCache = ConcurrentHashMap<String, String>()

    data class AnissiaSubtitleMatch(
        val animeNo: Int,
        val subject: String,
        val originalSubject: String,
        val episode: String,
        val subtitleUrl: String
    )

    fun hasKorean(text: String): Boolean {
        return text.any { it in '\uAC00'..'\uD7A3' }
    }

    /**
     * 리애니(reanime.cz) 검색창에 넣을 영문/로마자 제목 해석
     * (애니시아 조회 -> AniList GraphQL 조회 -> 무료 번역 + AniList 보조 순)
     */
    fun resolveEnglishTitleForSiteSync(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""
        if (!hasKorean(trimmed)) return trimmed

        titleCache[trimmed]?.let { return it }

        // 1) 애니시아에서 먼저 매칭되는 제목 확인
        val match = findSubtitleMatchSync(trimmed)
        if (match != null) {
            if (match.originalSubject.isNotBlank() && !hasKorean(match.originalSubject)) {
                titleCache[trimmed] = match.originalSubject
                return match.originalSubject
            }
            if (match.subject.isNotBlank() && !hasKorean(match.subject)) {
                titleCache[trimmed] = match.subject
                return match.subject
            }
            if (match.originalSubject.isNotBlank()) {
                queryAniListTitleSync(match.originalSubject)?.let { resolved ->
                    titleCache[trimmed] = resolved
                    return resolved
                }
            }
        }

        // 2) 한글 검색어로 AniList 직접 조회
        queryAniListTitleSync(trimmed)?.let { resolved ->
            titleCache[trimmed] = resolved
            return resolved
        }

        // 3) 무료 번역으로 영문 변환 후 AniList 재조회
        val translatedEn = translateFreeKoToEnSync(trimmed)
        if (translatedEn.isNotBlank() && !hasKorean(translatedEn)) {
            val resolved = queryAniListTitleSync(translatedEn) ?: translatedEn
            titleCache[trimmed] = resolved
            return resolved
        }

        return trimmed
    }

    private fun queryAniListTitleSync(searchSeed: String): String? {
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

    private fun translateFreeKoToEnSync(text: String): String {
        return runCatching {
            val q = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
            val endpoint = "https://api.mymemory.translated.net/get?q=$q&langpair=ko|en"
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
                val translated = JSONObject(body)
                    .optJSONObject("responseData")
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

    /**
     * 제목(한글/일어/영문)으로 애니시아에서 매칭되는 자막 다운로드 URL 검색
     */
    fun findSubtitleMatchSync(
        queryTitle: String,
        episodeHint: String? = null
    ): AnissiaSubtitleMatch? {
        val clean = queryTitle.trim()
        if (clean.isEmpty()) return null

        val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
        val listEndpoints = listOf(
            "$API_BASE/anime/list?q=$encoded",
            "$API_BASE/anime/list?page=0&q=$encoded"
        )

        val candidates = ArrayList<JSONObject>()
        for (endpoint in listEndpoints) {
            candidates.addAll(fetchJsonObjects(endpoint))
            if (candidates.isNotEmpty()) break
        }

        if (candidates.isEmpty()) {
            for (week in 0..6) {
                candidates.addAll(fetchJsonObjects("$API_BASE/anime/schedule/$week"))
            }
        }

        if (candidates.isEmpty()) return null

        val normQuery = clean.replace(" ", "").lowercase(Locale.ROOT)
        val matchedAnime = candidates.firstOrNull { item ->
            val subj = item.optString("subject", item.optString("title", "")).trim()
            val orig = item.optString("originalSubject", item.optString("originalTitle", "")).trim()
            val combined = "$subj $orig".replace(" ", "").lowercase(Locale.ROOT)
            combined.contains(normQuery) ||
                normQuery.contains(subj.replace(" ", "").lowercase(Locale.ROOT).ifEmpty { "___" })
        } ?: candidates.first()

        val animeNo = matchedAnime.optInt("animeNo", matchedAnime.optInt("id", -1))
        val subject = matchedAnime.optString("subject", matchedAnime.optString("title", clean)).trim()
        val originalSubject = matchedAnime.optString(
            "originalSubject",
            matchedAnime.optString("originalTitle", "")
        ).trim()

        if (animeNo <= 0) return null

        val epEndpoints = listOf(
            "$API_BASE/anime/caption/$animeNo",
            "$API_BASE/caption/$animeNo",
            "$API_BASE/anime/detail/$animeNo"
        )

        for (epUrl in epEndpoints) {
            val captions = fetchJsonObjects(epUrl)
            if (captions.isEmpty()) continue

            val chosen = if (!episodeHint.isNullOrBlank()) {
                captions.firstOrNull { cap ->
                    val epVal = cap.optString("episode", cap.optString("ep", ""))
                    epVal.contains(episodeHint, ignoreCase = true)
                } ?: captions.first()
            } else {
                captions.first()
            }

            val subUrl = extractSubtitleUrlFromJson(chosen)
            if (!subUrl.isNullOrBlank()) {
                val epLabel = chosen.optString("episode", chosen.optString("ep", "")).trim()
                return AnissiaSubtitleMatch(
                    animeNo = animeNo,
                    subject = subject,
                    originalSubject = originalSubject,
                    episode = epLabel,
                    subtitleUrl = resolveAbsoluteUrl(subUrl)
                )
            }
        }

        return null
    }

    private fun extractSubtitleUrlFromJson(obj: JSONObject): String? {
        val keys = listOf("url", "fileUrl", "captionUrl", "subUrl", "downloadUrl", "link", "path")
        for (k in keys) {
            val v = obj.optString(k, "").trim()
            if (v.isNotBlank() && v != "null") return v
        }
        val files = obj.optJSONArray("files") ?: obj.optJSONArray("captions") ?: obj.optJSONArray("list")
        if (files != null && files.length() > 0) {
            for (i in 0 until files.length()) {
                val item = files.opt(i)
                if (item is JSONObject) {
                    val nested = extractSubtitleUrlFromJson(item)
                    if (!nested.isNullOrBlank()) return nested
                } else if (item is String && item.isNotBlank()) {
                    return item
                }
            }
        }
        return null
    }

    private fun resolveAbsoluteUrl(raw: String): String {
        return when {
            raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/") -> "$BASE_URL${raw.trimStart('/')}"
            else -> "$BASE_URL$raw"
        }
    }

    private fun fetchJsonObjects(endpoint: String): List<JSONObject> {
        return runCatching {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 6000
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Referer", BASE_URL)
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching emptyList()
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
                            ?: obj.optJSONArray("captions")
                            ?: JSONArray().apply { put(obj) }
                    }
                    else -> return@runCatching emptyList()
                }

                List(arr.length()) { idx -> arr.optJSONObject(idx) }
                    .filterNotNull()
            } finally {
                conn.disconnect()
            }
        }.getOrElse { emptyList() }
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
