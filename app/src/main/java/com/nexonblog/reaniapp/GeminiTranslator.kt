package com.nexonblog.reaniapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class GeminiTranslator {

    private val preferredModels = listOf(
        "gemini-3.0",
        "gemini-3.1"
    )

    suspend fun translateCuesToKorean(
        apiKey: String,
        cues: List<SubtitleEngine.Cue>,
        batchSize: Int = 20,
        onProgress: (percent: Int, statusText: String) -> Unit
    ): List<SubtitleEngine.Cue> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotEmpty()) { "Gemini API 키를 먼저 입력해 주세요." }
        if (cues.isEmpty()) return@withContext emptyList()

        val result = ArrayList<SubtitleEngine.Cue>(cues.size)
        val total = cues.size
        var activeModel = preferredModels.first()
        var fallbackChunkCount = 0

        onProgress(0, "번역 준비 중 ($activeModel)...")

        var startIdx = 0
        while (startIdx < total) {
            val endIdx = minOf(startIdx + batchSize, total)
            val chunk = cues.subList(startIdx, endIdx)

            val translatedTexts = try {
                translateChunkWithFallback(
                    apiKey = cleanKey,
                    lines = chunk.map { it.text },
                    initialModel = activeModel,
                    onModelSwitched = { switchedTo -> activeModel = switchedTo }
                )
            } catch (_: Exception) {
                fallbackChunkCount++
                chunk.map { it.text }
            }

            for (i in chunk.indices) {
                val original = chunk[i]
                val koText = translatedTexts.getOrElse(i) { original.text }
                    .let(::cleanLine)
                    .ifBlank { original.text }
                result.add(original.copy(text = koText))
            }

            startIdx = endIdx
            val percent = ((result.size.toFloat() / total.toFloat()) * 100f)
                .toInt()
                .coerceIn(1, 100)
            onProgress(
                percent,
                "한국어 자막 번역 중... ${result.size}/$total ($percent%) [$activeModel]"
            )
        }

        val doneMsg = if (fallbackChunkCount > 0) {
            "번역 완료 (100%, 원문 유지 구간: $fallbackChunkCount)"
        } else {
            "번역 완료 (100%, $activeModel)"
        }
        onProgress(100, doneMsg)
        result
    }

    private fun translateChunkWithFallback(
        apiKey: String,
        lines: List<String>,
        initialModel: String,
        onModelSwitched: (String) -> Unit
    ): List<String> {
        val models = buildList {
            add(initialModel)
            for (m in preferredModels) {
                if (m !in this) add(m)
            }
        }

        var lastError: Exception? = null
        for (model in models) {
            for (attempt in 1..2) {
                try {
                    val out = callGeminiApi(apiKey, model, lines)
                    if (model != initialModel) {
                        onModelSwitched(model)
                    }
                    return out
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < 2) {
                        Thread.sleep(600L)
                    }
                }
            }
        }
        throw lastError ?: IllegalStateException("번역 실패")
    }

    private fun callGeminiApi(apiKey: String, model: String, lines: List<String>): List<String> {
        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }

        val inputArray = JSONArray()
        for (i in lines.indices) {
            val item = JSONObject()
            item.put("id", i)
            item.put("text", lines[i])
            inputArray.put(item)
        }

        val prompt = listOf(
            "애니메이션 자막을 자연스러운 한국어로만 번역하세요.",
            "원문은 함께 출력하지 말고 순수 한국어 번역문만 반환하세요.",
            "일본어 인명은 [성 + 이름] 순서로 표기하세요 (예: 우치하 이타치).",
            "입력 개수(${lines.size}개)와 같은 길이의 JSON 문자열 배열만 반환하세요."
        ).joinToString(" ")

        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().put("text", inputArray.toString())))
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.2)
                    put("responseMimeType", "application/json")
                }
            )
        }

        try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: $raw")
            }

            val root = JSONObject(raw)
            val candidates = root.optJSONArray("candidates") ?: throw IllegalStateException("candidates 없음")
            if (candidates.length() == 0) throw IllegalStateException("후보 없음")

            val parts = candidates.getJSONObject(0)
                .optJSONObject("content")
                ?.optJSONArray("parts")
                ?: throw IllegalStateException("parts 없음")

            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                sb.append(parts.getJSONObject(i).optString("text", ""))
            }

            val cleaned = sb.toString().trim()
            val arr = extractArray(cleaned, lines.size)
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                out.add(arr.optString(i, lines.getOrElse(i) { "" }))
            }
            if (out.size != lines.size) {
                throw IllegalStateException("줄 수 불일치")
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun extractArray(text: String, expectedSize: Int): JSONArray {
        val s = text.trim()
        if (s.startsWith("[")) return JSONArray(s)
        if (s.startsWith("{")) {
            val obj = JSONObject(s)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val a = obj.optJSONArray(keys.next())
                if (a != null && a.length() == expectedSize) return a
            }
        }
        val start = s.indexOf('[')
        val end = s.lastIndexOf(']')
        if (start >= 0 && end > start) {
            return JSONArray(s.substring(start, end + 1))
        }
        throw IllegalStateException("JSON 배열 추출 실패")
    }

    private fun cleanLine(raw: String): String {
        val parts = raw.split("\n")
        val cleanedLines = ArrayList<String>(parts.size)
        for (p in parts) {
            val t = p.trim()
            if (t.isNotEmpty()) {
                val idx = t.indexOf(" / ")
                if (idx > 0) {
                    val left = t.substring(0, idx)
                    val right = t.substring(idx + 3).trim()
                    val leftKo = left.any { it in '\uAC00'..'\uD7A3' }
                    val rightKo = right.any { it in '\uAC00'..'\uD7A3' }
                    cleanedLines.add(if (!leftKo && rightKo) right else t)
                } else {
                    cleanedLines.add(t)
                }
            }
        }
        return cleanedLines.joinToString("\n").trim()
    }
}
