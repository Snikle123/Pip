package com.pip.companion.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

enum class VoiceGender {
    MALE,
    FEMALE,
    OTHER
}

data class VoiceChoice(
    val id: String,
    val label: String,
    val gender: VoiceGender,
    val score: Int
)

object VoiceCatalog {
    const val AUTO_MALE = ""
    const val AUTO_FEMALE = "__AUTO_FEMALE__"

    private val knownMaleTokens = listOf(
        "male", "-iom", "-tpd", "-iol", "-rjs", "-gbb", "-gbd", "-aub", "-aud",
        "-inb", "-ind", "-m0", "-m1", "-m2", "_m0", "_m1", "guy", "matthew", "daniel", "james", "ryan"
    )
    private val knownFemaleTokens = listOf(
        "female", "-sfg", "-iob", "-iog", "-tpf", "-tpc", "-gba", "-gbc",
        "-fis", "-aua", "-auc", "-ina", "-inc", "-f0", "-f1", "_f0", "_f1", "aria", "jenny", "sara", "emma"
    )

    fun detectGender(voice: Voice): VoiceGender {
        val name = voice.name.lowercase()
        val features = voice.features?.joinToString(" ")?.lowercase().orEmpty()

        val hasFemale = features.contains("female") || knownFemaleTokens.any { name.contains(it) }
        val hasMale = (features.contains("male") && !features.contains("female")) ||
            (knownMaleTokens.any { name.contains(it) } && !name.contains("female"))

        return when {
            hasMale && !hasFemale -> VoiceGender.MALE
            hasFemale && !hasMale -> VoiceGender.FEMALE
            else -> VoiceGender.OTHER
        }
    }

    private fun qualityScore(voice: Voice): Int {
        var score = 0
        if (voice.locale.country.equals(Locale.getDefault().country, ignoreCase = true)) score += 30
        if (!voice.isNetworkConnectionRequired) score += 25
        if (voice.quality >= Voice.QUALITY_HIGH) score += 15
        return score
    }

    private fun normalizedKey(voice: Voice): String {
        val base = voice.name.lowercase()
            .replace(Regex("[-_](local|network)$"), "")
        return "${voice.locale.language}_${voice.locale.country}_$base"
    }

    fun deduplicatedEnglishVoices(voices: Set<Voice>?): List<Voice> {
        if (voices.isNullOrEmpty()) return emptyList()
        return voices
            .filter { it.locale.language.equals("en", ignoreCase = true) }
            .groupBy { normalizedKey(it) }
            .values
            .map { group ->
                group.minWithOrNull(
                    compareBy<Voice> { it.isNetworkConnectionRequired }
                        .thenByDescending { it.quality }
                ) ?: group.first()
            }
    }

    fun pickBestVoice(voices: Set<Voice>?, desiredGender: VoiceGender): Voice? {
        val english = deduplicatedEnglishVoices(voices)
        if (english.isEmpty()) return null

        val matching = english.filter { detectGender(it) == desiredGender }
        val pool = matching.ifEmpty { english }
        return pool.maxByOrNull { qualityScore(it) }
    }

    fun listChoices(voices: Set<Voice>?): List<VoiceChoice> {
        return deduplicatedEnglishVoices(voices)
            .map { v ->
                val gender = detectGender(v)
                val qScore = qualityScore(v)
                VoiceChoice(
                    id = v.name,
                    label = formatLabel(v, gender),
                    gender = gender,
                    score = qScore
                )
            }
            .sortedWith(
                compareBy<VoiceChoice> {
                    when (it.gender) {
                        VoiceGender.MALE -> 0
                        VoiceGender.FEMALE -> 1
                        VoiceGender.OTHER -> 2
                    }
                }.thenByDescending { it.score }.thenBy { it.label }
            )
    }

    private fun formatLabel(voice: Voice, gender: VoiceGender): String {
        val country = voice.locale.country.ifBlank { "EN" }
        val shortCode = voice.name
            .substringAfter("-x-", voice.name.substringAfterLast('-'))
            .replace(Regex("[-_](local|network)$", RegexOption.IGNORE_CASE), "")
            .take(14)
        val tag = when (gender) {
            VoiceGender.MALE -> "Male"
            VoiceGender.FEMALE -> "Female"
            VoiceGender.OTHER -> "Neutral"
        }
        return "$country · $shortCode ($tag)"
    }
}

class VoiceController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var preferredVoiceName: String = ""
    private var focusRequest: AudioFocusRequest? = null

    private var duckVolumeEnabled: Boolean = true
    private var duckVolumePercent: Int = 20
    private var savedMusicVolume: Int? = null
    private var appliedDuckedVolume: Int? = null

    private var activeBatchId: String = ""
    private var lastBatchIndex: Int = 0

    init {
        createTtsEngine()
    }

    private fun createTtsEngine() {
        val googleEngine = "com.google.android.tts"
        val hasGoogleTts = try {
            context.packageManager.getPackageInfo(googleEngine, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

        val listener = TextToSpeech.OnInitListener { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                tts?.language = Locale.US
                tts?.setSpeechRate(1.05f)
                val speechAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                tts?.setAudioAttributes(speechAttrs)
                applySelectedVoice()
            }
        }

        tts = if (hasGoogleTts) {
            TextToSpeech(context, listener, googleEngine)
        } else {
            TextToSpeech(context, listener)
        }
    }

    fun setPreferredVoice(voiceName: String) {
        preferredVoiceName = voiceName
        if (ttsReady) {
            mainHandler.post { applySelectedVoice() }
        }
    }

    fun setDuckingConfig(enabled: Boolean, targetPercent: Int) {
        duckVolumeEnabled = enabled
        duckVolumePercent = targetPercent.coerceIn(0, 80)
    }

    private fun applySelectedVoice() {
        val engine = tts ?: return
        val voices = try {
            engine.voices
        } catch (_: Throwable) {
            null
        } ?: return

        val chosen = when (preferredVoiceName) {
            VoiceCatalog.AUTO_MALE -> VoiceCatalog.pickBestVoice(voices, VoiceGender.MALE)
            VoiceCatalog.AUTO_FEMALE -> VoiceCatalog.pickBestVoice(voices, VoiceGender.FEMALE)
            else -> voices.firstOrNull { it.name == preferredVoiceName }
                ?: VoiceCatalog.pickBestVoice(voices, VoiceGender.MALE)
        }

        if (chosen != null) {
            try {
                engine.voice = chosen
            } catch (_: Throwable) {
            }
        }
    }

    fun startListening(
        onPartial: (String) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            stopSpeaking(restoreVolume = false)
            engageAudioDucking()

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                releaseAudioDucking()
                onError("Voice recognition service is unavailable on this device.")
                return@post
            }

            try {
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}

                        override fun onError(error: Int) {
                            releaseAudioDucking()
                            val msg = when (error) {
                                SpeechRecognizer.ERROR_AUDIO -> "Mic audio error."
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Grant Microphone permission in Pip settings."
                                SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that — try again."
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error while listening."
                                else -> "Voice error ($error)."
                            }
                            onError(msg)
                        }

                        override fun onResults(results: Bundle?) {
                            releaseAudioDucking()
                            val text = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                ?.trim()
                            if (!text.isNullOrBlank()) {
                                onResult(text)
                            } else {
                                onError("Didn't catch that — try again.")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                            if (!partial.isNullOrBlank()) onPartial(partial)
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
                }
                speechRecognizer?.startListening(intent)
            } catch (t: Throwable) {
                releaseAudioDucking()
                onError(t.message ?: "Unable to start microphone.")
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            try {
                speechRecognizer?.stopListening()
            } catch (_: Throwable) {
            }
            releaseAudioDucking()
        }
    }

    fun speak(text: String, onStart: () -> Unit = {}, onDone: () -> Unit = {}) {
        mainHandler.post {
            if (!ttsReady) {
                onDone()
                return@post
            }
            applySelectedVoice()

            val cleanText = text
                .replace(Regex("[*_`#>]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()

            if (cleanText.isBlank()) {
                onDone()
                return@post
            }

            // Split long multi-paragraph replies into sentence chunks so TTS never stalls or cuts off
            val chunks = splitIntoSpeechChunks(cleanText)
            val batchId = UUID.randomUUID().toString()
            activeBatchId = batchId
            lastBatchIndex = chunks.lastIndex

            ensureAccessibilityStreamAudible()
            engageAudioDucking()

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    if (id == "${batchId}_0") {
                        mainHandler.post { onStart() }
                    }
                }

                override fun onDone(id: String?) {
                    if (id == "${batchId}_$lastBatchIndex" && activeBatchId == batchId) {
                        activeBatchId = ""
                        mainHandler.post {
                            releaseAudioDucking()
                            onDone()
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id != null && id.startsWith(batchId) && activeBatchId == batchId) {
                        activeBatchId = ""
                        mainHandler.post {
                            releaseAudioDucking()
                            onDone()
                        }
                    }
                }
            })

            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ACCESSIBILITY.toString())
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }

            chunks.forEachIndexed { index, chunk ->
                val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                tts?.speak(chunk, mode, params, "${batchId}_$index")
            }
        }
    }

    private fun splitIntoSpeechChunks(text: String): List<String> {
        val rawSentences = text.split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (rawSentences.isEmpty()) return listOf(text)

        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (sentence in rawSentences) {
            if (current.isNotEmpty() && current.length + sentence.length > 260) {
                chunks.add(current.toString().trim())
                current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        if (current.isNotEmpty()) {
            chunks.add(current.toString().trim())
        }
        return chunks.ifEmpty { listOf(text) }
    }

    fun stopSpeaking(restoreVolume: Boolean = true) {
        mainHandler.post {
            activeBatchId = ""
            try {
                tts?.stop()
            } catch (_: Throwable) {
            }
            if (restoreVolume) {
                releaseAudioDucking()
            }
        }
    }

    private fun ensureAccessibilityStreamAudible() {
        try {
            val maxA11y = audioManager.getStreamMaxVolume(AudioManager.STREAM_ACCESSIBILITY)
            val curA11y = audioManager.getStreamVolume(AudioManager.STREAM_ACCESSIBILITY)
            val minDesired = (maxA11y * 0.75f).roundToInt().coerceAtLeast(1)
            if (maxA11y > 0 && curA11y < minDesired) {
                audioManager.setStreamVolume(AudioManager.STREAM_ACCESSIBILITY, minDesired, 0)
            }
        } catch (_: Throwable) {
        }
    }

    private fun engageAudioDucking() {
        if (focusRequest == null) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()

            focusRequest = req
            audioManager.requestAudioFocus(req)
        }

        if (!duckVolumeEnabled) return
        try {
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (maxVol <= 0) return

            if (savedMusicVolume == null) {
                savedMusicVolume = currentVol
            }

            val baseline = savedMusicVolume ?: currentVol
            val targetVol = ((maxVol * (duckVolumePercent / 100f)).roundToInt())
                .coerceIn(0, maxVol)

            if (baseline > targetVol) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                appliedDuckedVolume = targetVol
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseAudioDucking() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null

        val original = savedMusicVolume
        val ducked = appliedDuckedVolume
        savedMusicVolume = null
        appliedDuckedVolume = null

        if (original != null && ducked != null) {
            try {
                val nowVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (nowVol == ducked) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun release() {
        mainHandler.post {
            activeBatchId = ""
            try {
                speechRecognizer?.destroy()
                speechRecognizer = null
                tts?.stop()
                tts?.shutdown()
                tts = null
            } catch (_: Throwable) {
            }
            releaseAudioDucking()
        }
    }
}