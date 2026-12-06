package com.pip.companion.model

import android.view.KeyEvent

enum class BubbleState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

data class PointerSpot(
    val x: Float,
    val y: Float,
    val label: String? = null
)

data class ChatMessage(
    val isUser: Boolean,
    val text: String,
    val pointerX: Float? = null,
    val pointerY: Float? = null,
    val pointerLabel: String? = null,
    val pointers: List<PointerSpot> = emptyList()
)

data class GeminiResult(
    val replyText: String,
    val detectedGame: String? = null,
    val pointerX: Float? = null,
    val pointerY: Float? = null,
    val pointerLabel: String? = null,
    val pointers: List<PointerSpot> = emptyList()
)

fun ChatMessage.effectivePointers(): List<PointerSpot> {
    if (pointers.isNotEmpty()) return pointers
    if (pointerX != null && pointerY != null) {
        return listOf(PointerSpot(pointerX, pointerY, pointerLabel))
    }
    return emptyList()
}

fun GeminiResult.effectivePointers(): List<PointerSpot> {
    if (pointers.isNotEmpty()) return pointers
    if (pointerX != null && pointerY != null) {
        return listOf(PointerSpot(pointerX, pointerY, pointerLabel))
    }
    return emptyList()
}

data class ModelOption(
    val id: String,
    val label: String
)

object AvailableModels {
    val presets = listOf(
        ModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen"),
        ModelOption("gemini-3.8-flash", "Gemini 3.8 Flash"),
        ModelOption("gemini-3.6-flash", "Gemini 3.6 Flash"),
        ModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite"),
        ModelOption("gemini-4-carbon", "Gemini 4 Carbon")
    )
}

enum class HotkeyPreset(
    val id: String,
    val label: String,
    val key1: Int,
    val key2: Int
) {
    L3_R3("l3_r3", "L3 + R3", KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR),
    SELECT_START("select_start", "Select + Start", KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START),
    L1_R1("l1_r1", "L1 + R1", KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1),
    L2_R2("l2_r2", "L2 + R2", KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2),
    NONE("none", "Disabled", KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_UNKNOWN);

    companion object {
        fun fromId(id: String): HotkeyPreset = entries.firstOrNull { it.id == id } ?: L3_R3
    }
}