package com.nexonblog.reaniapp

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

object JimakuClient {

    const val BASE_URL = "https://jimaku.cc/"

    data class JimakuSubtitleResult(
        val title: String,
        val fileName: String,
        val bytes: ByteArray
    )

    fun fetchSubtitleBytesSync(
        animeTitle: String,
        episodeHint: String? = null
    ): JimakuSubtitleResult? {
        val cleanTitle = animeTitle.trim()
        if (cleanTitle.isEmpty()) return null

        val encoded = URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8.name())
        val searchUrls = listOf(
            "${BASE_URL}search?query=$encoded",
            "${BASE_URL}?s=$encoded",
            "${BASE_URL}api/entries/search?query=$encoded"
        )

        val subtitleLinks = LinkedHashSet<String>()
        val detailLinks = LinkedHashSet<String>()

        for (searchUrl in searchUrls) {
            val body = fetchText(searchUrl) ?: continue
            extractLinksFromPayload(body, detailLinks, subtitleLinks)
            if (subtitleLinks.isNotEmpty() || detailLinks.isNotEmpty()) break
        }

        if (subtitleLinks.isEmpty()) {
            for (detailUrl in detailLinks.take(4)) {
                val detailBody = fetchText(detailUrl) ?: continue
                extractLinksFromPayload(detailBody, detailLinks, subtitleLinks)
                if (subtitleLinks.isNotEmpty()) break
            }
        }

        if (subtitleLinks.isEmpty()) return null

        val chosenUrl = if (!episodeHint.isNullOrBlank()) {
            subtitleLinks.firstOrNull { link ->
                link.contains(episodeHint, ignoreCase = true)
            } ?: subtitleLinks.first()
        } else {
            subtitleLinks.first()
        }

        val fileBytes = fetchBytes(chosenUrl) ?: return null
        if (fileBytes.isEmpty()) return null

        val fileName = Uri.parse(chosenUrl).lastPathSegment
            ?.takeIf { it.isNotBlank() }
            ?: "jimaku_subtitle.srt"

        return JimakuSubtitleResult(
            title = cleanTitle,
            fileName = fileName,
            bytes = fileBytes
        )
    }

    private fun extractLinksFromPayload(
        payload: String,
        detailLinks: LinkedHashSet<String>,
        subtitleLinks: LinkedHashSet<String>
    ) {
        val trimmed = payload.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            runCatching {
                val urls = ArrayList<String>()
                collectJsonStrings(trimmed, urls)
                for (raw in urls) {
                    val abs = resolveAbsoluteUrl(raw)
                    if (isDirectSubtitleFile(abs)) {
                        subtitleLinks.add(abs)
                    } else if (abs.contains("jimaku.cc", ignoreCase = true)) {
                        detailLinks.add(abs)
                    }
                }
            }
        }

        val hrefPattern = Pattern.compile("(?:href|src)=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
        val matcher = hrefPattern.matcher(trimmed)
        while (matcher.find()) {
            val rawHref = matcher.group(1)?.trim().orEmpty()
            if (rawHref.isEmpty() || rawHref.startsWith("#") || rawHref.startsWith("javascript:", true)) {
                continue
            }
            val abs = resolveAbsoluteUrl(rawHref)
            if (!abs.contains("jimaku.cc", ignoreCase = true) && !isDirectSubtitleFile(abs)) {
                continue
            }
            if (isDirectSubtitleFile(abs)) {
                subtitleLinks.add(abs)
            } else if (abs.contains("/entry/", true) || abs.contains("/anime/", true) || abs.contains("/files/", true)) {
                detailLinks.add(abs)
            }
        }
    }

    private fun collectJsonStrings(jsonStr: String, out: MutableList<String>) {
        if (jsonStr.startsWith("[")) {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is String -> out.add(item)
                    is JSONObject, is JSONArray -> collectJsonStrings(item.toString(), out)
                }
            }
        } else if (jsonStr.startsWith("{")) {
            val obj = JSONObject(jsonStr)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.opt(k)
                when (v) {
                    is String -> out.add(v)
                    is JSONObject, is JSONArray -> collectJsonStrings(v.toString(), out)
                }
            }
        }
    }

    private fun isDirectSubtitleFile(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains(".srt") ||
            lower.contains(".ass") ||
            lower.contains(".ssa") ||
            lower.contains(".vtt") ||
            lower.contains(".zip") ||
            lower.contains("/download")
    }

    private fun resolveAbsoluteUrl(raw: String): String {
        return when {
            raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/") -> "${BASE_URL.trimEnd('/')}$raw"
            else -> "${BASE_URL.trimEnd('/')}/$raw"
        }
    }

    private fun fetchText(targetUrl: String): String? {
        val bytes = fetchBytes(targetUrl) ?: return null
        return bytes.toString(StandardCharsets.UTF_8)
    }

    private fun fetchBytes(targetUrl: String): ByteArray? {
        return runCatching {
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 12000
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 15; SM-S938N) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
                setRequestProperty("Referer", BASE_URL)
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var read = input.read(buf)
                    while (read != -1) {
                        out.write(buf, 0, read)
                        read = input.read(buf)
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
