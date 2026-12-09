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
                    .let(::sanitizeKoreanSubtitle)
                    .ifBlank { original.text }

                result.add(original.copy(text = koText))
            }

            startIdx = endIdx
            val percent = ((result.size.toFloat() / total.toFloat()) * 100f)
                .toInt()
                .coerceIn(1, 100)
            onProgress(
                percent,
                "한국어 자막 번역 중... ${result.size}/$total ($percent\%) [$activeModel]"
            )
        }

        val doneMsg = if (fallbackChunkCount > 0) {
            "번역 완료 (100%, 일부 구간 원문 유지: $fallbackChunkCount)"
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
        val orderedModels = buildList {
            add(initialModel)
            for (m in preferredModels) {
                if (m !in this) add(m)
            }
        }

        var lastError: Exception? = null
        for (model in orderedModels) {
            for (attempt in 1..2) {
                try {
                    val translated = callGeminiApi(apiKey, model, lines)
                    if (model != initialModel) {
                        onModelSwitched(model)
                    }
                    return translated
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < 2) {
                        Thread.sleep(600L)
                    }
                }
            }
        }

        throw lastError ?: IllegalStateException("Gemini 번역 요청에 실패했습니다.")
    }

    private fun callGeminiApi(apiKey: String, model: String, lines: List<String>): List<String> {
        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val url = URL(endpoint)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }

        val inputArray = JSONArray()
        for ((idx, line) in lines.withIndex()) {
            val item = JSONObject()
            item.put("id", idx)
            item.put("text", line)
            inputArray.put(item)
        }

        val systemInstruction = listOf(
            "당신은 애니메이션 자막 전문 한국어 번역기입니다.",
            "규칙:",
            "1. 입력된 자막 배열의 각 항목을 자연스러운 한국어로만 번역하세요.",
            "2. 원문(영어/일본어/중국어 등)을 자막에 함께 출력하거나 겹쳐 쓰지 마세요. 순수 한국어 번역문만 반환하세요.",
            "3. 일본어 인명은 반드시 [성 + 이름] 순서로 표기하세요 (예: 우치하 이타치, 고죠 사토루, 코쿠토 미키야).",
            "4. 여러 줄 자막은 줄바꿈을 유지하세요.",
            "5. 반드시 입력 항목 수(${lines.size}개)와 동일한 길이의 JSON 문자열 배열만 반환하세요. 마크다운 코드블록을 쓰지 마세요."
        ).joinToString("\n")

        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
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
            val readerStream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawResponse = BufferedReader(InputStreamReader(readerStream, StandardCharsets.UTF_8)).use {
                it.readText()
            }

            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code ($model):$rawResponse")
            }

            val root = JSONObject(rawResponse)
            val candidates = root.optJSONArray("candidates")
                ?: throw IllegalStateException("응답에 candidates가 없습니다.")
            if (candidates.length() == 0) {
                throw IllegalStateException("응답 후보가 비어 있습니다.")
            }

            val parts = candidates.getJSONObject(0)
                .optJSONObject("content")
                ?.optJSONArray("parts")
                ?: throw IllegalStateException("응답 content/parts가 없습니다.")

            val textOut = buildString {
                for (i in 0 until parts.length()) {
                    append(parts.getJSONObject(i).optString("text", ""))
                }
            }.trim()

            val cleanedJson = textOut
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

            val parsedArray = extractStringJsonArray(cleanedJson, lines.size)
            val outList = ArrayList<String>(parsedArray.length())
            for (i in 0 until parsedArray.length()) {
                outList.add(parsedArray.optString(i, lines.getOrElse(i) { "" }))
            }

            if (outList.size != lines.size) {
                throw IllegalStateException("번역 줄 수 불일치: 기대 ${lines.size}, 실제 ${outList.size}")
            }

            return outList
        } finally {
            conn.disconnect()
        }
    }

    private fun extractStringJsonArray(rawJson: String, expectedSize: Int): JSONArray {
        val trimmed = rawJson.trim()
        if (trimmed.startsWith("[")) {
            return JSONArray(trimmed)
        }
        if (trimmed.startsWith("{")) {
            val obj = JSONObject(trimmed)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val arr = obj.optJSONArray(keys.next())
                if (arr != null && arr.length() == expectedSize) {
                    return arr
                }
            }
        }
        val arrayStart = trimmed.indexOf('[')
        val arrayEnd = trimmed.lastIndexOf(']')
        if (arrayStart >= 0 && arrayEnd > arrayStart) {
            return JSONArray(trimmed.substring(arrayStart, arrayEnd + 1))
        }
        throw IllegalStateException("JSON 배열 파싱 실패")
    }

    private fun sanitizeKoreanSubtitle(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .lines()
            .map { line ->
                val trimmed = line.trim()
                val slashIdx = trimmed.indexOf(" / ")
                if (slashIdx > 0) {
                    val left = trimmed.substring(0, slashIdx)
                    val right = trimmed.substring(slashIdx + 3).trim()
                    val hasKoreanOnLeft = left.any { it in '\uAC00'..'\uD7A3' }
                    val hasKoreanOnRight = right.any { it in '\uAC00'..'\uD7A3' }
                    if (!hasKoreanOnLeft && hasKoreanOnRight) right else trimmed
                } else {
                    trimmed
                }
            }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }
}
