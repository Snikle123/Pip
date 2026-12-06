package com.pip.companion.model

data class PointerSpot(
    val x: Float,
    val y: Float,
    val label: String? = null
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