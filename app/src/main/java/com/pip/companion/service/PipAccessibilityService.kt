package com.pip.companion.service

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.pip.companion.ai.GeminiClient
import com.pip.companion.audio.VoiceController
import com.pip.companion.data.PipPreferences
import com.pip.companion.data.PipSettings
import com.pip.companion.model.BubbleState
import com.pip.companion.model.ChatMessage
import com.pip.companion.model.HotkeyPreset
import com.pip.companion.overlay.PipOverlayManager
import com.pip.companion.shizuku.ShizukuManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class PipAccessibilityService : AccessibilityService() {

    companion object {
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        @Volatile
        var activeInstance: PipAccessibilityService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var prefs: PipPreferences
    private lateinit var overlay: PipOverlayManager
    private lateinit var voice: VoiceController
    private lateinit var shizuku: ShizukuManager
    private val gemini = GeminiClient()

    private var settings = PipSettings()
    private var currentForegroundPkg: String? = null
    private var currentWindowHint: String? = null
    private var activeSessionPkg: String? = null
    private var detectedGameTitle: String? = null
    private val chatHistory = mutableListOf<ChatMessage>()

    private val pressedKeys = mutableSetOf<Int>()
    private var lastHotkeyTriggerMs = 0L
    private var isListening = false
    private var isBusy = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        _isRunning.value = true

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
                    if (!next) voice.stopSpeaking()
                }
            },
            onToggleWalkthrough = {
                scope.launch { prefs.setWalkthroughMode(!settings.walkthroughMode) }
            },
            onResetChat = { resetSession(clearGame = false) },
            onGameOverride = { newTitle ->
                detectedGameTitle = newTitle
                overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
                overlay.renderMessages(chatHistory)
            },
            onPositionChanged = { bucket, x, y ->
                scope.launch { prefs.saveBubblePosition(bucket, x, y) }
            },
            onReplayPointer = { x, y, label ->
                overlay.closeCard()
                overlay.showPointer(x, y, label)
            }
        )
        overlay.onBubbleTapCallback = {
            overlay.openCard(chatHistory, detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
        }

        scope.launch {
            prefs.settingsFlow.collect { updated ->
                settings = updated
                overlay.updateMeta(detectedGameTitle, updated.voiceEnabled, updated.walkthroughMode)
                evaluateBubbleVisibility()
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return

        // Ignore Pip itself, system UI, and soft keyboards
        if (pkg == packageName ||
            pkg == "com.android.systemui" ||
            pkg.contains("inputmethod") ||
            pkg.contains("honeyboard") ||
            pkg.contains("gboard")
        ) return

        val titleHint = event.text
            ?.joinToString(" ") { it.toString() }
            ?.trim()
            ?.takeIf { it.isNotBlank() && it.length < 80 }

        currentForegroundPkg = pkg
        if (titleHint != null) currentWindowHint = titleHint

        // Auto-reset session when switching to a different watched emulator/game
        if (pkg in settings.watchedPackages && activeSessionPkg != null && activeSessionPkg != pkg) {
            resetSession(clearGame = true)
        }
        if (pkg in settings.watchedPackages) {
            activeSessionPkg = pkg
        }

        evaluateBubbleVisibility()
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
    }

    override fun onDestroy() {
        activeInstance = null
        _isRunning.value = false
        overlay.hideBubble()
        voice.release()
        shizuku.unbind()
        scope.cancel()
        super.onDestroy()
    }

    fun openPipOverlayNow() {
        scope.launch {
            val bucket = overlay.currentOrientationBucket()
            val saved = prefs.getBubblePositionFlow(bucket).first()
            overlay.showBubble(saved)
            overlay.openCard(chatHistory, detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
        }
    }

    private fun evaluateBubbleVisibility() {
        val pkg = currentForegroundPkg
        val shouldShow = settings.alwaysShowBubble || (pkg != null && pkg in settings.watchedPackages)
        if (shouldShow) {
            scope.launch {
                val bucket = overlay.currentOrientationBucket()
                val saved = prefs.getBubblePositionFlow(bucket).first()
                overlay.showBubble(saved)
            }
        } else {
            overlay.hideBubble()
        }
    }

    private fun triggerHotkeyVoiceSession() {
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

    private fun handleUserQuestion(prompt: String) {
        if (isBusy) return
        isBusy = true
        voice.stopSpeaking()

        chatHistory.add(ChatMessage(isUser = true, text = prompt))
        overlay.renderMessages(chatHistory)
        overlay.updateState(BubbleState.THINKING, "Peeking at your screen...")

        scope.launch {
            try {
                // Temporarily hide Pip overlays so the game screen is 100% unobstructed
                overlay.setOverlaysVisibleForCapture(false)
                delay(150L)
                val screenshot = captureScreenBitmap()
                overlay.setOverlaysVisibleForCapture(true)

                val romHint = if (settings.shizukuEnabled && !activeSessionPkg.isNullOrBlank()) {
                    shizuku.findRecentRomHint(activeSessionPkg!!)
                } else null

                overlay.updateState(BubbleState.THINKING, "Thinking...")

                val result = gemini.ask(
                    apiKey = settings.apiKey,
                    modelId = settings.modelId,
                    userPrompt = prompt,
                    screenshot = screenshot,
                    history = chatHistory.dropLast(1),
                    currentGame = detectedGameTitle,
                    romHint = romHint,
                    windowHint = currentWindowHint,
                    walkthroughMode = settings.walkthroughMode
                )

                screenshot?.recycle()

                result.fold(
                    onSuccess = { reply ->
                        if (!reply.detectedGame.isNullOrBlank() && detectedGameTitle.isNullOrBlank()) {
                            detectedGameTitle = reply.detectedGame
                            overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
                        }

                        chatHistory.add(
                            ChatMessage(
                                isUser = false,
                                text = reply.replyText,
                                pointerX = reply.pointerX,
                                pointerY = reply.pointerY,
                                pointerLabel = reply.pointerLabel
                            )
                        )
                        overlay.renderMessages(chatHistory)

                        if (reply.pointerX != null && reply.pointerY != null) {
                            overlay.showPointer(reply.pointerX, reply.pointerY, reply.pointerLabel)
                        }

                        if (settings.voiceEnabled) {
                            voice.speak(
                                text = reply.replyText,
                                onStart = { overlay.updateState(BubbleState.SPEAKING, "Speaking...") },
                                onDone = { overlay.updateState(BubbleState.IDLE, null) }
                            )
                        } else {
                            overlay.updateState(BubbleState.IDLE, null)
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
        voice.stopSpeaking()
        chatHistory.clear()
        if (clearGame) detectedGameTitle = null
        overlay.updateMeta(detectedGameTitle, settings.voiceEnabled, settings.walkthroughMode)
        overlay.renderMessages(chatHistory)
        overlay.updateState(BubbleState.IDLE, null)
    }
}