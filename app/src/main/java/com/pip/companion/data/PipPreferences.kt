package com.pip.companion.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pip.companion.model.HotkeyPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pip_prefs")

data class PipSettings(
    val apiKey: String = "",
    val modelId: String = "gemini-3.5-flash-lite",
    val fastThinking: Boolean = true,
    val voiceEnabled: Boolean = true,
    val voiceName: String = "",
    val duckGameVolume: Boolean = true,
    val duckVolumePercent: Int = 20,
    val autoPeekPointer: Boolean = true,
    val autoMinimizeAfterReply: Boolean = false,
    val walkthroughMode: Boolean = false,
    val alwaysShowBubble: Boolean = false,
    val shizukuEnabled: Boolean = true,
    val hotkeyPreset: HotkeyPreset = HotkeyPreset.L3_R3,
    val watchedPackages: Set<String> = DEFAULT_EMULATOR_PACKAGES
)

val DEFAULT_EMULATOR_PACKAGES = setOf(
    "org.mupen64plusae.v3.fzurita.pro",
    "org.mupen64plusae.v3.fzurita",
    "com.retroarch",
    "com.retroarch.aarch64",
    "xyz.aethersx2.android",
    "org.dolphinemu.dolphinemu",
    "org.ppsspp.ppsspp",
    "org.ppsspp.ppssppgold",
    "me.magnum.melonds",
    "com.dsemu.drastic",
    "io.github.lime3ds.android",
    "org.citra.citra_emu",
    "dev.eden.eden_emulator",
    "org.yuzu.yuzu_emu",
    "com.github.aenu.aps3e",
    "com.github.stenzek.duckstation",
    "com.flycast.emulator",
    "com.explusalpha.Snes9xPlus",
    "com.fastemulator.gba",
    "org.gopher64.android"
)

class PipPreferences(private val context: Context) {

    private object Keys {
        val API_KEY = stringPreferencesKey("api_key")
        val MODEL_ID = stringPreferencesKey("model_id")
        val FAST_THINKING = booleanPreferencesKey("fast_thinking")
        val VOICE_ENABLED = booleanPreferencesKey("voice_enabled")
        val VOICE_NAME = stringPreferencesKey("voice_name")
        val DUCK_GAME_VOLUME = booleanPreferencesKey("duck_game_volume")
        val DUCK_VOLUME_PERCENT = intPreferencesKey("duck_volume_percent")
        val AUTO_PEEK_POINTER = booleanPreferencesKey("auto_peek_pointer")
        val AUTO_MINIMIZE_AFTER_REPLY = booleanPreferencesKey("auto_minimize_after_reply")
        val WALKTHROUGH_MODE = booleanPreferencesKey("walkthrough_mode")
        val ALWAYS_SHOW_BUBBLE = booleanPreferencesKey("always_show_bubble")
        val SHIZUKU_ENABLED = booleanPreferencesKey("shizuku_enabled")
        val HOTKEY_PRESET = stringPreferencesKey("hotkey_preset")
        val WATCHED_PACKAGES = stringSetPreferencesKey("watched_packages")
    }

    val settingsFlow: Flow<PipSettings> = context.dataStore.data.map { prefs ->
        PipSettings(
            apiKey = prefs[Keys.API_KEY] ?: "",
            modelId = prefs[Keys.MODEL_ID] ?: "gemini-3.5-flash-lite",
            fastThinking = prefs[Keys.FAST_THINKING] ?: true,
            voiceEnabled = prefs[Keys.VOICE_ENABLED] ?: true,
            voiceName = prefs[Keys.VOICE_NAME] ?: "",
            duckGameVolume = prefs[Keys.DUCK_GAME_VOLUME] ?: true,
            duckVolumePercent = (prefs[Keys.DUCK_VOLUME_PERCENT] ?: 20).coerceIn(0, 80),
            autoPeekPointer = prefs[Keys.AUTO_PEEK_POINTER] ?: true,
            autoMinimizeAfterReply = prefs[Keys.AUTO_MINIMIZE_AFTER_REPLY] ?: false,
            walkthroughMode = prefs[Keys.WALKTHROUGH_MODE] ?: false,
            alwaysShowBubble = prefs[Keys.ALWAYS_SHOW_BUBBLE] ?: false,
            shizukuEnabled = prefs[Keys.SHIZUKU_ENABLED] ?: true,
            hotkeyPreset = HotkeyPreset.fromId(prefs[Keys.HOTKEY_PRESET] ?: HotkeyPreset.L3_R3.id),
            watchedPackages = prefs[Keys.WATCHED_PACKAGES] ?: DEFAULT_EMULATOR_PACKAGES
        )
    }

    suspend fun setApiKey(value: String) {
        context.dataStore.edit { it[Keys.API_KEY] = value.trim() }
    }

    suspend fun setModelId(value: String) {
        context.dataStore.edit { it[Keys.MODEL_ID] = value.trim().ifEmpty { "gemini-3.5-flash-lite" } }
    }

    suspend fun setFastThinking(fast: Boolean) {
        context.dataStore.edit { it[Keys.FAST_THINKING] = fast }
    }

    suspend fun setVoiceEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.VOICE_ENABLED] = enabled }
    }

    suspend fun setVoiceName(name: String) {
        context.dataStore.edit { it[Keys.VOICE_NAME] = name }
    }

    suspend fun setDuckGameVolume(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DUCK_GAME_VOLUME] = enabled }
    }

    suspend fun setDuckVolumePercent(percent: Int) {
        context.dataStore.edit { it[Keys.DUCK_VOLUME_PERCENT] = percent.coerceIn(0, 80) }
    }

    suspend fun setAutoPeekPointer(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_PEEK_POINTER] = enabled }
    }

    suspend fun setAutoMinimizeAfterReply(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_MINIMIZE_AFTER_REPLY] = enabled }
    }

    suspend fun setWalkthroughMode(walkthrough: Boolean) {
        context.dataStore.edit { it[Keys.WALKTHROUGH_MODE] = walkthrough }
    }

    suspend fun setAlwaysShowBubble(always: Boolean) {
        context.dataStore.edit { it[Keys.ALWAYS_SHOW_BUBBLE] = always }
    }

    suspend fun setShizukuEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SHIZUKU_ENABLED] = enabled }
    }

    suspend fun setHotkeyPreset(preset: HotkeyPreset) {
        context.dataStore.edit { it[Keys.HOTKEY_PRESET] = preset.id }
    }

    suspend fun toggleWatchedPackage(packageName: String) {
        context.dataStore.edit { prefs ->
            val current = (prefs[Keys.WATCHED_PACKAGES] ?: DEFAULT_EMULATOR_PACKAGES).toMutableSet()
            if (current.contains(packageName)) current.remove(packageName) else current.add(packageName)
            prefs[Keys.WATCHED_PACKAGES] = current
        }
    }

    suspend fun saveBubblePosition(bucket: String, x: Int, y: Int) {
        context.dataStore.edit { prefs ->
            prefs[intPreferencesKey("bubble_x_$bucket")] = x
            prefs[intPreferencesKey("bubble_y_$bucket")] = y
        }
    }

    fun getBubblePositionFlow(bucket: String): Flow<Pair<Int, Int>?> = context.dataStore.data.map { prefs ->
        val x = prefs[intPreferencesKey("bubble_x_$bucket")]
        val y = prefs[intPreferencesKey("bubble_y_$bucket")]
        if (x != null && y != null) x to y else null
    }
}