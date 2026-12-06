package com.pip.companion.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.res.Configuration
import android.graphics.Bitmap
import android.service.quicksettings.TileService
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.pip.companion.ai.GeminiClient
import com.pip.companion.audio.VoiceController
import com.pip.companion.data.PipPreferences
import com.pip.companion.data.PipSettings
import com.pip.companion.model.BubbleState
import com.pip.companion.model.ChatMessage
import com.pip.companion.model.HotkeyPreset
import com.pip.companion.model.effectivePointers
import com.pip.companion.overlay.PipOverlayManager
import com.pip.companion.shizuku.ShizukuManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class PipAccessibilityService : AccessibilityService() {

    companion object {
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isManualOverlayEnabled = MutableStateFlow(false)
        val isManualOverlayEnabled: StateFlow<Boolean> = _isManualOverlayEnabled.asStateFlow()

        @Volatile
        var activeInstance: PipAccessibilityService? = null
            private set

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.google.android.googlequicksearchbox",
            "com.google.android.tts",
            "com.google.android.as",
            "com.google.android.inputmethod.latin",
            "com.samsung.android.honeyboard",
            "com.samsung.android.game.gametools",
            "com.samsung.android.game.gos",
            "com.samsung.android.app.smartcapture",
            "com.samsung.android.app.cocktailbarservice",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var prefs: PipPreferences
    private lateinit var overlay: PipOverlayManager
    private lateinit var voice: VoiceController
    private lateinit var shizuku: ShizukuManager
    private val gemini = GeminiClient()

    private var settings = PipSettings()
    private var hasLoadedInitialSettings = false
    private var currentForegroundPkg: String? = null
    private var currentWindowHint: String? = null
    private var activeSessionPkg: String? = null
    private var detectedGameTitle: String? = null
    private val chatHistory = mutableListOf<ChatMessage>()

    private val pressedKeys = mutableSetOf<Int>()
    private var lastHotkeyTriggerMs = 0L
    private var isListening = false
    private var isBusy = false
    private var isSpeaking = false
    private var isTestingFromApp = false
    private var hideDebounceJob: Job? = null
    private var autoMinimizeJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        _isRunning.value = true
        notifyTileState()

        prefs = PipPreferences(applicationContext)
        voice = VoiceController(applicationContext)
        shizuku = ShizukuManager(applicationContext)

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        overlay = PipOverlayManager(
            context = applicationContext,
            windowManager = wm,
            onAskSubmitted = { prompt -> handleUserQuestion(prompt) },
            onMicClicked = { toggleVoiceInput() },
            onToggleVoice = {
                scope.launch {
                    val next = !settings.voiceEnabled
                    prefs.setVoiceEnabled(next)
                    if (!next) {
                        voice.stopSpeaking()
                        isSpeaking = false
                        overlay.updateState(BubbleState.IDLE, null)
                    }
                }
            },
            onToggleWalkthrough = {
                scope.launch { prefs.setWalkthroughMode(!settings.walkthroughMode) }
            },
            onResetChat = { resetSession(clearGame = true) },
            onGameOverride = { newTitle ->
                detectedGameTitle = newTitle
                overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
                overlay.renderMessages(chatHistory)
            },
            onPositionChanged = { bucket, x, y ->
                scope.launch { prefs.saveBubblePosition(bucket, x, y) }
            },
            onReplayPointers = { spots ->
                autoMinimizeJob?.cancel()
                overlay.showPointers(
                    spots = spots,
                    autoPeekCard = true,
                    restoreCardOnDismiss = true
                )
            },
            onRepeatReply = { msg ->
                if (!isListening && !isBusy) {
                    autoMinimizeJob?.cancel()
                    val spots = msg.effectivePointers()
                    if (spots.isNotEmpty()) {
                        overlay.showPointers(
                            spots = spots,
                            autoPeekCard = settings.autoPeekPointer,
                            restoreCardOnDismiss = true
                        )
                    }
                    if (settings.voiceEnabled) {
                        voice.stopSpeaking(restoreVolume = false)
                        isSpeaking = true
                        voice.speak(
                            text = msg.text,
                            onStart = { overlay.updateState(BubbleState.SPEAKING, "Speaking...") },
                            onDone = {
                                isSpeaking = false
                                overlay.updateState(BubbleState.IDLE, null)
                            }
                        )
                    }
                }
            },
            onCardClosed = {
                autoMinimizeJob?.cancel()
                isTestingFromApp = false
                evaluateBubbleVisibility(immediate = false)
            }
        )
        overlay.onBubbleTapCallback = {
            autoMinimizeJob?.cancel()
            overlay.openCard(chatHistory, detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
        }

        scope.launch {
            prefs.settingsFlow.collect { updated ->
                val prev = settings
                settings = updated

                voice.setPreferredVoice(updated.voiceName)
                voice.setDuckingConfig(updated.duckGameVolume, updated.duckVolumePercent)
                overlay.updateMeta(detectedGameTitle, updated.voiceEnabled, updated.walkthroughMode)

                val visibilityChanged = !hasLoadedInitialSettings ||
                    prev.alwaysShowBubble != updated.alwaysShowBubble ||
                    prev.watchedPackages != updated.watchedPackages

                hasLoadedInitialSettings = true
                if (visibilityChanged) {
                    evaluateBubbleVisibility(immediate = false)
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val eventPkg = event.packageName?.toString() ?: return
        if (isIgnoredPackage(eventPkg)) return

        val resolvedPkg = resolveActiveAppPackage(eventPkg) ?: return
        if (isIgnoredPackage(resolvedPkg)) return

        val titleHint = event.text
            ?.joinToString(" ") { it.toString() }
            ?.trim()
            ?.takeIf { it.isNotBlank() && it.length < 80 }

        currentForegroundPkg = resolvedPkg
        if (resolvedPkg in settings.watchedPackages) {
            if (titleHint != null) {
                currentWindowHint = titleHint
            }
            if (activeSessionPkg != null && activeSessionPkg != resolvedPkg && !isSpeaking && !isListening && !isBusy) {
                detectedGameTitle = null
                overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
            }
            activeSessionPkg = resolvedPkg
            isTestingFromApp = false
        }

        evaluateBubbleVisibility(immediate = false)
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val preset = settings.hotkeyPreset
        if (preset == HotkeyPreset.NONE) return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                pressedKeys.add(event.keyCode)
                if (pressedKeys.contains(preset.key1) && pressedKeys.contains(preset.key2)) {
                    val now = System.currentTimeMillis()
                    if (now - lastHotkeyTriggerMs > 1500L) {
                        lastHotkeyTriggerMs = now
                        triggerHotkeyVoiceSession()
                        return true
                    }
                }
            }
            KeyEvent.ACTION_UP -> {
                pressedKeys.remove(event.keyCode)
            }
        }
        return false
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scope.launch {
            val bucket = overlay.currentOrientationBucket()
            val saved = prefs.getBubblePositionFlow(bucket).first()
            overlay.applySavedPosition(saved)
        }
    }

    override fun onInterrupt() {
        voice.stopSpeaking()
        isSpeaking = false
    }

    override fun onDestroy() {
        activeInstance = null
        _isRunning.value = false
        _isManualOverlayEnabled.value = false
        notifyTileState()
        hideDebounceJob?.cancel()
        autoMinimizeJob?.cancel()
        overlay.hideBubble()
        voice.release()
        shizuku.unbind()
        scope.cancel()
        super.onDestroy()
    }

    fun openPipOverlayNow() {
        isTestingFromApp = true
        hideDebounceJob?.cancel()
        autoMinimizeJob?.cancel()
        scope.launch {
            val bucket = overlay.currentOrientationBucket()
            val saved = prefs.getBubblePositionFlow(bucket).first()
            overlay.showBubble(saved)
            overlay.openCard(chatHistory, detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
        }
    }

    fun toggleManualOverlay() {
        val next = !_isManualOverlayEnabled.value
        _isManualOverlayEnabled.value = next
        notifyTileState()
        if (next) {
            hideDebounceJob?.cancel()
            scope.launch {
                val bucket = overlay.currentOrientationBucket()
                val saved = prefs.getBubblePositionFlow(bucket).first()
                overlay.showBubble(saved)
            }
        } else {
            isTestingFromApp = false
            evaluateBubbleVisibility(immediate = true)
        }
    }

    private fun notifyTileState() {
        try {
            TileService.requestListeningState(
                applicationContext,
                ComponentName(applicationContext, PipTileService::class.java)
            )
        } catch (_: Throwable) {
        }
    }

    private fun isIgnoredPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return pkg == packageName ||
            pkg in IGNORED_PACKAGES ||
            lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("speech") ||
            lower.contains("voiceinteraction")
    }

    private fun resolveActiveAppPackage(fallbackPkg: String): String? {
        try {
            val appWindows = windows?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val focused = appWindows?.firstOrNull { it.isFocused } ?: appWindows?.firstOrNull { it.isActive }
            val winPkg = focused?.root?.packageName?.toString()
            if (!winPkg.isNullOrBlank() && !isIgnoredPackage(winPkg)) {
                return winPkg
            }
        } catch (_: Throwable) {
        }

        val rootPkg = try {
            rootInActiveWindow?.packageName?.toString()
        } catch (_: Throwable) {
            null
        }
        if (!rootPkg.isNullOrBlank() && !isIgnoredPackage(rootPkg)) {
            return rootPkg
        }

        return fallbackPkg
    }

    private fun evaluateBubbleVisibility(immediate: Boolean) {
        val pkg = currentForegroundPkg
        val shouldShow = settings.alwaysShowBubble ||
            _isManualOverlayEnabled.value ||
            isTestingFromApp ||
            (pkg != null && pkg in settings.watchedPackages)

        if (shouldShow) {
            hideDebounceJob?.cancel()
            scope.launch {
                val bucket = overlay.currentOrientationBucket()
                val saved = prefs.getBubblePositionFlow(bucket).first()
                overlay.showBubble(saved)
            }
            return
        }

        if (overlay.isCardOpen() || isListening || isBusy || isSpeaking) {
            hideDebounceJob?.cancel()
            return
        }

        hideDebounceJob?.cancel()
        if (immediate) {
            overlay.hideBubble()
        } else {
            hideDebounceJob = scope.launch {
                delay(650L)
                val latestPkg = currentForegroundPkg
                val stillShouldHide = !settings.alwaysShowBubble &&
                    !_isManualOverlayEnabled.value &&
                    !isTestingFromApp &&
                    !overlay.isCardOpen() &&
                    !isListening &&
                    !isBusy &&
                    !isSpeaking &&
                    (latestPkg == null || latestPkg !in settings.watchedPackages)
                if (stillShouldHide) {
                    overlay.hideBubble()
                }
            }
        }
    }

    private fun triggerHotkeyVoiceSession() {
        hideDebounceJob?.cancel()
        autoMinimizeJob?.cancel()
        scope.launch {
            val bucket = overlay.currentOrientationBucket()
            val saved = prefs.getBubblePositionFlow(bucket).first()
            overlay.showBubble(saved)
            overlay.openCard(chatHistory, detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
            if (!isListening && !isBusy) {
                startVoiceInput()
            }
        }
    }

    private fun toggleVoiceInput() {
        if (isListening) {
            voice.stopListening()
            isListening = false
            overlay.updateState(BubbleState.IDLE, null)
        } else if (!isBusy) {
            startVoiceInput()
        }
    }

    private fun startVoiceInput() {
        hideDebounceJob?.cancel()
        autoMinimizeJob?.cancel()
        isListening = true
        overlay.updateState(BubbleState.LISTENING, "Listening... speak your question")
        voice.startListening(
            onPartial = { partial ->
                overlay.updateState(BubbleState.LISTENING, "Hearing: \"$partial\"")
            },
            onResult = { spokenText ->
                isListening = false
                handleUserQuestion(spokenText)
            },
            onError = { err ->
                isListening = false
                overlay.updateState(BubbleState.IDLE, err)
            }
        )
    }

    private fun scheduleAutoMinimizeIfEnabled(delayMs: Long) {
        if (!settings.autoMinimizeAfterReply) return
        autoMinimizeJob?.cancel()
        autoMinimizeJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            while (overlay.isPointerVisible() || isSpeaking || isListening || isBusy) {
                delay(200L)
            }
            if (settings.autoMinimizeAfterReply) {
                overlay.closeCard(notify = true)
            }
        }
    }

    private fun handleUserQuestion(prompt: String) {
        if (isBusy) return
        hideDebounceJob?.cancel()
        autoMinimizeJob?.cancel()
        isBusy = true
        isSpeaking = false
        voice.stopSpeaking(restoreVolume = false)

        chatHistory.add(ChatMessage(isUser = true, text = prompt))
        overlay.renderMessages(chatHistory)
        overlay.updateState(BubbleState.THINKING, "Thinking...")

        scope.launch {
            try {
                overlay.setOverlaysVisibleForCapture(false)
                delay(140L)
                val screenshot = captureScreenBitmap()
                overlay.setOverlaysVisibleForCapture(true)

                val romHint = if (settings.shizukuEnabled && !activeSessionPkg.isNullOrBlank()) {
                    shizuku.findRecentRomHint(activeSessionPkg!!)
                } else null

                val result = gemini.ask(
                    apiKey = settings.apiKey,
                    modelId = settings.modelId,
                    userPrompt = prompt,
                    screenshot = screenshot,
                    history = chatHistory.dropLast(1),
                    currentGame = detectedGameTitle,
                    romHint = romHint,
                    windowHint = currentWindowHint,
                    walkthroughMode = settings.walkthroughMode,
                    fastThinking = settings.fastThinking
                )

                screenshot?.recycle()

                result.fold(
                    onSuccess = { reply ->
                        val candidateGame = reply.detectedGame?.trim()
                        val isPipSelf = candidateGame != null && (
                            candidateGame.equals("Pip", ignoreCase = true) ||
                                candidateGame.contains("Pip Overlay", ignoreCase = true) ||
                                candidateGame.contains("Pip Gaming", ignoreCase = true)
                        )
                        if (!candidateGame.isNullOrBlank() && !isPipSelf && detectedGameTitle.isNullOrBlank()) {
                            detectedGameTitle = candidateGame
                            overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
                        }

                        val spots = reply.effectivePointers()
                        chatHistory.add(
                            ChatMessage(
                                isUser = false,
                                text = reply.replyText,
                                pointerX = reply.pointerX,
                                pointerY = reply.pointerY,
                                pointerLabel = reply.pointerLabel,
                                pointers = spots
                            )
                        )
                        overlay.renderMessages(chatHistory)

                        if (spots.isNotEmpty()) {
                            overlay.showPointers(
                                spots = spots,
                                autoPeekCard = settings.autoPeekPointer,
                                restoreCardOnDismiss = !settings.autoMinimizeAfterReply
                            )
                        }

                        if (settings.voiceEnabled) {
                            isSpeaking = true
                            voice.speak(
                                text = reply.replyText,
                                onStart = { overlay.updateState(BubbleState.SPEAKING, "Speaking...") },
                                onDone = {
                                    isSpeaking = false
                                    overlay.updateState(BubbleState.IDLE, null)
                                    scheduleAutoMinimizeIfEnabled(300L)
                                }
                            )
                        } else {
                            overlay.updateState(BubbleState.IDLE, null)
                            scheduleAutoMinimizeIfEnabled(3500L)
                        }
                    },
                    onFailure = { error ->
                        chatHistory.add(
                            ChatMessage(isUser = false, text = error.message ?: "Something went wrong.")
                        )
                        overlay.renderMessages(chatHistory)
                        overlay.updateState(BubbleState.IDLE, null)
                    }
                )
            } finally {
                isBusy = false
            }
        }
    }

    private suspend fun captureScreenBitmap(): Bitmap? = withTimeoutOrNull(3000L) {
        val deferred = CompletableDeferred<Bitmap?>()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        scope.launch(Dispatchers.Default) {
                            val swBitmap = try {
                                val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                val copy = hw?.copy(Bitmap.Config.ARGB_8888, false)
                                hw?.recycle()
                                copy
                            } catch (_: Throwable) {
                                null
                            } finally {
                                screenshot.hardwareBuffer.close()
                            }
                            deferred.complete(swBitmap)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        deferred.complete(null)
                    }
                }
            )
        } catch (_: Throwable) {
            deferred.complete(null)
        }
        deferred.await()
    }

    private fun resetSession(clearGame: Boolean) {
        autoMinimizeJob?.cancel()
        voice.stopSpeaking()
        isSpeaking = false
        chatHistory.clear()
        if (clearGame) detectedGameTitle = null
        overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
        overlay.renderMessages(chatHistory)
        overlay.updateState(BubbleState.IDLE, null)
    }
}