package com.pip.companion.ai

import android.graphics.Bitmap
import android.util.Base64
import com.pip.companion.model.ChatMessage
import com.pip.companion.model.GeminiResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class GeminiClient {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun ask(
        apiKey: String,
        modelId: String,
        userPrompt: String,
        screenshot: Bitmap?,
        history: List<ChatMessage>,
        currentGame: String?,
        romHint: String?,
        windowHint: String?,
        walkthroughMode: Boolean,
        fastThinking: Boolean = true
    ): Result<GeminiResult> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Add your Gemini API key in the Pip app first."))
        }

        try {
            val systemInstruction = buildSystemPrompt(
                currentGame = currentGame,
                romHint = romHint,
                windowHint = windowHint,
                walkthroughMode = walkthroughMode
            )

            val contents = JSONArray()
            history.takeLast(10).forEach { msg ->
                val turn = JSONObject().apply {
                    put("role", if (msg.isUser) "user" else "model")
                    put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                }
                contents.put(turn)
            }

            val currentParts = JSONArray()
            currentParts.put(JSONObject().put("text", userPrompt))

            if (screenshot != null) {
                val base64 = bitmapToCompressedBase64(screenshot)
                currentParts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", base64)
                    )
                )
            }

            contents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", currentParts)
            )

            val cleanModel = modelId.trim().removePrefix("models/")
            val useThinkingConfig = fastThinking && supportsThinkingLevel(cleanModel)

            val firstAttempt = executeRequest(
                apiKey = apiKey,
                cleanModel = cleanModel,
                systemInstruction = systemInstruction,
                contents = contents,
                includeLowThinking = useThinkingConfig
            )

            // Fallback cleanly if a custom/older model rejects thinkingConfig
            if (firstAttempt.isFailure && useThinkingConfig) {
                val msg = firstAttempt.exceptionOrNull()?.message.orEmpty()
                if (msg.contains("400") && msg.contains("thinking", ignoreCase = true)) {
                    return@withContext executeRequest(
                        apiKey = apiKey,
                        cleanModel = cleanModel,
                        systemInstruction = systemInstruction,
                        contents = contents,
                        includeLowThinking = false
                    )
                }
            }

            firstAttempt
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun executeRequest(
        apiKey: String,
        cleanModel: String,
        systemInstruction: String,
        contents: JSONArray,
        includeLowThinking: Boolean
    ): Result<GeminiResult> {
        val genConfig = JSONObject().apply {
            put("temperature", 0.4)
            put("maxOutputTokens", 2048)
            if (includeLowThinking) {
                put("thinkingConfig", JSONObject().put("thinkingLevel", "LOW"))
            }
        }

        val payload = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            put("contents", contents)
            put("generationConfig", genConfig)
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent"
        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("x-goog-api-key", apiKey.trim())
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val apiMsg = try {
                    JSONObject(bodyString).optJSONObject("error")?.optString("message")
                } catch (_: Throwable) {
                    null
                }
                return Result.failure(
                    RuntimeException("Gemini error (${response.code}): ${apiMsg ?: bodyString.take(180)}")
                )
            }

            val json = JSONObject(bodyString)
            val candidates = json.optJSONArray("candidates")
            val parts = candidates?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")

            val rawBuilder = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    if (part.optBoolean("thought", false)) continue
                    val text = part.optString("text", "")
                    if (text.isNotEmpty()) rawBuilder.append(text)
                }
            }

            val rawText = rawBuilder.toString().trim()
            if (rawText.isEmpty()) {
                return Result.failure(RuntimeException("Pip received an empty response."))
            }

            return Result.success(parseStructuredTags(rawText))
        }
    }

    private fun supportsThinkingLevel(modelId: String): Boolean {
        val m = modelId.lowercase()
        return (m.contains("gemini-4") || m.contains("gemini-3")) && !m.contains("lite")
    }

    private fun buildSystemPrompt(
        currentGame: String?,
        romHint: String?,
        windowHint: String?,
        walkthroughMode: Boolean
    ): String {
        val styleRule = if (walkthroughMode) {
            "MODE: FULL WALKTHROUGH. Give direct, clear, actionable step-by-step instructions to beat the current boss, puzzle, or stage. Keep it crisp and easy to follow while holding a controller."
        } else {
            "MODE: GENTLE HINT. Give a spoiler-free nudge in 2-4 short sentences that points the player in the right direction without giving away the full solution unless they explicitly ask for it."
        }

        val contextLines = buildString {
            if (!currentGame.isNullOrBlank()) appendLine("- Confirmed/detected game: $currentGame")
            if (!romHint.isNullOrBlank()) appendLine("- Active ROM/save filename hint: $romHint")
            if (!windowHint.isNullOrBlank()) appendLine("- Active emulator/window hint: $windowHint")
        }

        return """
            You are Pip, a friendly, sharp, concise gaming co-pilot sitting in the corner of the player's screen.
            Your answers are often read aloud via text-to-speech while the player is holding a controller, so keep language natural, punchy, and free of heavy markdown formatting.

            $styleRule

            KNOWN SESSION CONTEXT:
            ${contextLines.ifBlank { "- Identify the game from the screenshot if visible." }}

            OPTIONAL METADATA TAGS (put on their own line at the very top of your reply when helpful; they are stripped before speaking):
            1. If you identify the game (or refine it), include:
               [GAME:Exact Game Title]
            2. ONLY when the player asks where something is on screen (a switch, item, HUD element, menu option, enemy weak point, or path visible in the screenshot), include ONE normalized screen coordinate tag where x and y are decimals between 0.0 and 1.0 (0,0 = top-left; 1,1 = bottom-right):
               [POINT:0.50,0.50|Short Label]
        """.trimIndent()
    }

    private fun parseStructuredTags(raw: String): GeminiResult {
        var cleaned = raw
        var detectedGame: String? = null
        var pointX: Float? = null
        var pointY: Float? = null
        var pointLabel: String? = null

        val gameRegex = Regex("\\[GAME:([^\\]]+)\\]")
        gameRegex.find(cleaned)?.let { match ->
            detectedGame = match.groupValues[1].trim().takeIf { it.isNotBlank() }
            cleaned = cleaned.replace(match.value, "")
        }

        val pointRegex = Regex("\\[POINT:\\s*([0-9]*\\.?[0-9]+)\\s*,\\s*([0-9]*\\.?[0-9]+)(?:\\|([^\\]]*))?\\]")
        pointRegex.find(cleaned)?.let { match ->
            val x = match.groupValues[1].toFloatOrNull()
            val y = match.groupValues[2].toFloatOrNull()
            if (x != null && y != null) {
                pointX = x.coerceIn(0.05f, 0.95f)
                pointY = y.coerceIn(0.05f, 0.95f)
                pointLabel = match.groupValues.getOrNull(3)?.trim()?.takeIf { it.isNotBlank() }
            }
            cleaned = cleaned.replace(match.value, "")
        }

        return GeminiResult(
            replyText = cleaned.trim(),
            detectedGame = detectedGame,
            pointerX = pointX,
            pointerY = pointY,
            pointerLabel = pointLabel
        )
    }

    private fun bitmapToCompressedBase64(bitmap: Bitmap): String {
        val maxDim = 768
        val w = bitmap.width
        val h = bitmap.height
        val scale = minOf(1f, maxDim.toFloat() / maxOf(w, h))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (w * scale).toInt().coerceAtLeast(1),
                (h * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }

        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}