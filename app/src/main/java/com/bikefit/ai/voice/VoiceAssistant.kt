package com.bikefit.ai.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Голосовые подсказки соло-пользователю. Использует системный TTS без интернета:
 * русский голос, если он установлен на устройстве.
 */
class VoiceAssistant(context: Context) {

    private var tts: TextToSpeech? = null
    private var languageReady = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale("ru", "RU"))
                languageReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    fun speak(text: String) {
        if (!languageReady) return
        tts?.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "bikefit_${System.currentTimeMillis()}"
        )
    }

    fun speakPreparation() = speak("Приготовьтесь, займите посадку")

    fun speakCountdown() = speak("Три, два, один, запись пошла")

    fun speakFinished() = speak("Готово, замер завершён")

    fun shutdown() {
        tts?.shutdown()
        tts = null
        languageReady = false
    }
}
