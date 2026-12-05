package com.pip.companion.audio

import android.content.Context
import android.content.Intent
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

data class VoiceChoice(
    val id: String,
    val label: String,
    val maleScore: Int
)

object VoiceCatalog {
    private val knownMaleTokens = listOf(
        "male", "-iom", "-tpd", "-iol", "-rjs", "-gbb", "-gbd", "-aub", "-aud",
        "-m0", "-m1", "-m2", "_m0", "_m1", "sm0", "sm1", "guy", "matthew", "daniel"
    )
    private val knownFemaleTokens = listOf(
        "female", "-sfg", "-iob", "-iog", "-tpf", "-tpc", "-gba", "-gbc",
        "-fis", "-aua", "-auc", "-f0", "-f1", "_f0", "_f1", "sf0", "sf1"
    )

    fun scoreMaleVoice(voice: Voice): Int {
        val name = voice.name.lowercase()
        val features = voice.features?.joinToString(" ")?.lowercase().orEmpty()
        var score = 0

        if (features.contains("male") && !features.contains("female")) score += 120
        if (features.contains("female")) score -= 120
        if (knownMaleTokens.any { name.contains(it) } && !name.contains("female")) score += 100
        if (knownFemaleTokens.any { name.contains(it) }) score -= 100

        if (voice.locale.country.equals(Locale.getDefault().country, ignoreCase = true)) score += 25
        if (!voice.isNetworkConnectionRequired) score += 20
        if (voice.quality >= Voice.QUALITY_HIGH) score += 15
        return score
    }

    fun pickBestMaleVoice(voices: Set<Voice>?): Voice? {
        if (voices.isNullOrEmpty()) return null
        val targetLang = Locale.getDefault().language.ifBlank { "en" }
        val langVoices = voices.filter { it.locale.language.equals(targetLang, ignoreCase = true) }
            .ifEmpty { voices.filter { it.locale.language.equals("en", ignoreCase = true) } }
            .ifEmpty { voices.toList() }

        return langVoices.maxByOrNull { scoreMaleVoice(it) }
    }

    fun listChoices(voices: Set<Voice>?): List<VoiceChoice> {
        if (voices.isNullOrEmpty()) return emptyList()
        val targetLang = Locale.getDefault().language.ifBlank { "en" }
        return voices
            .filter {
                it.locale.language.equals(targetLang, ignoreCase = true) ||
                    it.locale.language.equals("en", ignoreCase = true)
            }
            .map { v ->
                val score = scoreMaleVoice(v)
                VoiceChoice(
                    id = v.name,
                    label = formatLabel(v, score),
                    maleScore = score
                )
            }
            .sortedWith(compareByDescending<VoiceChoice> { it.maleScore }.thenBy { it.label })
    }

    private fun formatLabel(voice: Voice, maleScore: Int): String {
        val country = voice.locale.country.ifBlank { voice.locale.language.uppercase() }
        val shortCode = voice.name
            .substringAfter("-x-", voice.name.substringAfterLast('-'))
            .replace("-local", "")
            .replace("-network", "")
            .take(14)
        val tag = when {
            maleScore >= 80 -> "Male"
            maleScore <= -80 -> "Female"
            else -> "Voice"
        }
        val mode = if (voice.isNetworkConnectionRequired) "Net" else "Local"
        return "$country · $shortCode ($tag, $mode)"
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

    init {
        tts = TextToSpeech(context) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(1.05f)
                applySelectedVoice()
            }
        }
    }

    fun setPreferredVoice(voiceName: String) {
        preferredVoiceName = voiceName
        if (ttsReady) {
            mainHandler.post { applySelectedVoice() }
        }
    }

    private fun applySelectedVoice() {
        val engine = tts ?: return
        val voices = try {
            engine.voices
        } catch (_: Throwable) {
            null
        } ?: return

        val chosen = if (preferredVoiceName.isNotBlank()) {
            voices.firstOrNull { it.name == preferredVoiceName } ?: VoiceCatalog.pickBestMaleVoice(voices)
        } else {
            VoiceCatalog.pickBestMaleVoice(voices)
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
            stopSpeaking()
            requestDuckFocus()

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                abandonDuckFocus()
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
                            abandonDuckFocus()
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
                            abandonDuckFocus()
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
                abandonDuckFocus()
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
            abandonDuckFocus()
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

            requestDuckFocus()
            val utteranceId = UUID.randomUUID().toString()

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    mainHandler.post { onStart() }
                }

                override fun onDone(id: String?) {
                    mainHandler.post {
                        abandonDuckFocus()
                        onDone()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    mainHandler.post {
                        abandonDuckFocus()
                        onDone()
                    }
                }
            })

            tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            try {
                tts?.stop()
            } catch (_: Throwable) {
            }
            abandonDuckFocus()
        }
    }

    private fun requestDuckFocus() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .build()

        focusRequest = req
        audioManager.requestAudioFocus(req)
    }

    private fun abandonDuckFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    fun release() {
        mainHandler.post {
            try {
                speechRecognizer?.destroy()
                speechRecognizer = null
                tts?.stop()
                tts?.shutdown()
                tts = null
            } catch (_: Throwable) {
            }
            abandonDuckFocus()
        }
    }
}