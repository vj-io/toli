package dev.toli.crew.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.toli.crew.ui.VoiceUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Speech to text with Android's own recogniser, on the phone when the phone offers that. Call from the main thread. */
class Voice(private val context: Context) {
    private val ui = MutableStateFlow(VoiceUi())
    val state: StateFlow<VoiceUi> = ui
    private var recognizer: SpeechRecognizer? = null

    fun start(lang: String, offline: Boolean = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
        stop()
        if (!offline && !SpeechRecognizer.isRecognitionAvailable(context)) {
            ui.value = VoiceUi(lang = lang, error = "This phone has no speech service. Type your request instead.")
            return
        }
        ui.value = VoiceUi(listening = true, lang = lang)
        recognizer = (if (offline && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)).apply {
            setRecognitionListener(Listener(lang, offline))
            startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
            )
        }
    }

    /** Keeps what was heard so far. */
    fun stop() {
        recognizer?.destroy()
        recognizer = null
        ui.value = ui.value.copy(listening = false)
    }

    private inner class Listener(private val lang: String, private val offline: Boolean) : RecognitionListener {
        private fun text(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

        override fun onPartialResults(b: Bundle?) { text(b).takeIf { it.isNotBlank() }?.let { ui.value = ui.value.copy(heard = it) } }
        override fun onResults(b: Bundle?) {
            text(b).takeIf { it.isNotBlank() }?.let { ui.value = ui.value.copy(heard = it) }
            stop()
        }

        override fun onError(error: Int) {
            // The phone's own recogniser often lacks the Hindi pack; the normal service may have it.
            val noPack = Build.VERSION.SDK_INT >= 31 &&
                (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
            if (offline && noPack) return start(lang, offline = false)
            stop()
            ui.value = ui.value.copy(
                error = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nothing heard. Tap the microphone and speak."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone to speak your request."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech needs the internet on this phone. Type your request instead."
                    else -> "Speech did not work. Type your request instead."
                },
            )
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
