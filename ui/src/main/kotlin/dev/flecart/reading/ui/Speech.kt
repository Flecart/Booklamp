package dev.flecart.reading.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/** Thin wrapper over Android TextToSpeech for Mandarin. Safe to call speak() before init (queued). */
class Speech(context: Context) {
    @Volatile private var ready = false
    private var pending: String? = null
    var available: Boolean = true
        private set
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            val r = tts.setLanguage(Locale.SIMPLIFIED_CHINESE)
            available = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            ready = true
            pending?.let { speak(it) }; pending = null
        } else available = false
    }

    fun speak(text: String, rate: Float = 0.9f) {
        if (!ready) { pending = text; return }
        tts.setSpeechRate(rate)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "shudeng-${text.hashCode()}")
    }

    fun shutdown() = tts.shutdown()
}

@Composable
fun rememberSpeech(): Speech {
    val ctx = LocalContext.current
    val speech = remember { Speech(ctx) }
    DisposableEffect(speech) { onDispose { speech.shutdown() } }
    return speech
}
