package com.pip.companion.model

import android.view.KeyEvent
import java.util.UUID

enum class BubbleState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

enum class HotkeyPreset(
    val id: String,
    val label: String,
    val key1: Int,
    val key2: Int
) {
    L3_R3("L3_R3", "L3 + R3 (Click Both Sticks)", KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR),
    SELECT_R2("SELECT_R2", "Select + R2", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_R2),
    SELECT_L1("SELECT_L1", "Select + L1", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_L1),
    NONE("NONE", "Disabled", -1, -1);

    companion object {
        fun fromId(id: String): HotkeyPreset = entries.firstOrNull { it.id == id } ?: L3_R3
    }
}

data class GeminiModelOption(
    val id: String,
    val label: String,
    val note: String
)

object AvailableModels {
    val presets = listOf(
        GeminiModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen", "Fastest & recommended for live gaming"),
        GeminiModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", "Strong vision + fast replies"),
        GeminiModelOption("gemini-3.6-flash", "Gemini 3.6 Flash", "Balanced multimodal fallback"),
        GeminiModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "Ultra-low latency & lowest cost"),
        GeminiModelOption("gemini-4-carbon", "Gemini 4 Carbon", "Deepest reasoning for tough puzzles")
    )
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String,
    val pointerX: Float? = null,
    val pointerY: Float? = null,
    val pointerLabel: String? = null,
    val pointers: List<PointerSpot> = emptyList(),
    val timestamp: Long = System.currentTimeMillis()
)

data class GeminiResult(
    val replyText: String,
    val detectedGame: String? = null,
    val pointerX: Float? = null,
    val pointerY: Float? = null,
    val pointerLabel: String? = null,
    val pointers: List<PointerSpot> = emptyList(),,
    val pointers: List<PointerSpot> = emptyList()
)