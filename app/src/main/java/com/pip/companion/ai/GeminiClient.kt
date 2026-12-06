package com.pip.companion.ai

import android.graphics.Bitmap
import android.util.Base64
import com.pip.companion.model.ChatMessage
import com.pip.companion.model.GeminiResult
import com.pip.companion.model.PointerSpot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class GeminiClient {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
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
            history.takeLast(8).forEach { msg ->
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

            val primaryModel = modelId.trim().removePrefix("models/").ifEmpty { "gemini-3.5-flash-lite" }
            val fallbackModels = listOf(
                primaryModel,
                "gemini-3.5-flash-lite",
                "gemini-3.8-flash",
                "gemini-3.6-flash"
            ).distinct()

            var lastError: Throwable = RuntimeException("All Gemini models are currently busy.")

            for (candidate in fallbackModels) {
                val useThinkingConfig = fastThinking && supportsThinkingLevel(candidate)
                var attempt = executeRequest(
                    apiKey = apiKey,
                    cleanModel = candidate,
                    systemInstruction = systemInstruction,
                    contents = contents,
                    includeLowThinking = useThinkingConfig
                )

                if (attempt.isFailure && useThinkingConfig) {
                    val msg = attempt.exceptionOrNull()?.message.orEmpty()
                    if (msg.contains("400") && msg.contains("thinking", ignoreCase = true)) {
                        attempt = executeRequest(
                            apiKey = apiKey,
                            cleanModel = candidate,
                            systemInstruction = systemInstruction,
                            contents = contents,
                            includeLowThinking = false
                        )
                    }
                }

                if (attempt.isSuccess) {
                    return@withContext attempt
                }

                val err = attempt.exceptionOrNull() ?: lastError
                lastError = err
                if (!shouldRetryWithFallback(err)) {
                    return@withContext Result.failure(err)
                }
            }

            Result.failure(lastError)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun shouldRetryWithFallback(err: Throwable): Boolean {
        if (err is SocketTimeoutException || err is InterruptedIOException) return true
        val msg = err.message.orEmpty().lowercase()
        return msg.contains("(429)") ||
            msg.contains("(500)") ||
            msg.contains("(502)") ||
            msg.contains("(503)") ||
            msg.contains("(504)") ||
            msg.contains("quota") ||
            msg.contains("rate limit") ||
            msg.contains("high demand") ||
            msg.contains("overloaded") ||
            msg.contains("timeout")
    }

    private fun executeRequest(
        apiKey: String,
        cleanModel: String,
        systemInstruction: String,
        contents: JSONArray,
        includeLowThinking: Boolean
    ): Result<GeminiResult> {
        return try {
            val genConfig = JSONObject().apply {
                put("temperature", 0.4)
                put("maxOutputTokens", 1536)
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

                Result.success(parseStructuredTags(rawText))
            }
        } catch (t: Throwable) {
            Result.failure(t)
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

            REQUIRED METADATA TAGS (put on their own line at the very top of your reply; they are stripped before speaking):
            1. ONLY if the screenshot shows an actual video game (never for Android home screens, settings menus, or the Pip companion app itself), include:
               [GAME:Exact Game Title]
            2. Whenever your answer refers to ONE OR MORE visible items, choices, bonuses, doors, switches, NPCs, enemies, HUD elements, menu options, or destinations on screen, include a separate normalized screen coordinate tag on its own line for EACH item mentioned (up to 4 items), where x and y are decimals between 0.00 and 1.00 (0,0 = top-left; 1,1 = bottom-right):
               [POINT:0.25,0.50|First Item]
               [POINT:0.50,0.50|Second Item]
        """.trimIndent()
    }

    private fun parseStructuredTags(raw: String): GeminiResult {
        var cleaned = raw
        var detectedGame: String? = null
        val spots = mutableListOf<PointerSpot>()

        val gameRegex = Regex("\\[GAME:([^\\]]+)\\]")
        gameRegex.find(cleaned)?.let { match ->
            detectedGame = match.groupValues[1].trim().takeIf { it.isNotBlank() }
            cleaned = cleaned.replace(match.value, "")
        }

        val pointRegex = Regex("\\[POINT:\\s*([0-9]*\\.?[0-9]+)\\s*,\\s*([0-9]*\\.?[0-9]+)(?:\\|([^\\]]*))?\\]")
        val matches = pointRegex.findAll(cleaned).toList()
        for (match in matches) {
            val x = match.groupValues[1].toFloatOrNull()
            val y = match.groupValues[2].toFloatOrNull()
            if (x != null && y != null && spots.size < 4) {
                val label = match.groupValues.getOrNull(3)?.trim()?.takeIf { it.isNotBlank() }
                spots.add(
                    PointerSpot(
                        x = x.coerceIn(0.05f, 0.95f),
                        y = y.coerceIn(0.05f, 0.95f),
                        label = label
                    )
                )
            }
            cleaned = cleaned.replace(match.value, "")
        }

        val first = spots.firstOrNull()
        return GeminiResult(
            replyText = cleaned.trim(),
            detectedGame = detectedGame,
            pointerX = first?.x,
            pointerY = first?.y,
            pointerLabel = first?.label,
            pointers = spots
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