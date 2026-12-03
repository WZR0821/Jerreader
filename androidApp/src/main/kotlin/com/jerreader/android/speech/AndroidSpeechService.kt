package com.jerreader.android.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jerreader.shared.domain.LanguageCode
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mirrors iOS `SpeechFeatureAvailability`: speech stays off in reading,
 * translation and contextual lookup while the interaction is redesigned,
 * and remains enabled only inside the word review card.
 */
object SpeechFeatureAvailability {
    const val IS_ENABLED = false
    const val LEARNING_REVIEW_IS_ENABLED = true
}

data class SpeechProgress(
    val text: String,
    val start: Int,
    val end: Int
)

class AndroidSpeechService(context: Context) : TextToSpeech.OnInitListener {
    private val initialized = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context.applicationContext, this)
    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()
    private val _speakingText = MutableStateFlow<String?>(null)
    val speakingText: StateFlow<String?> = _speakingText.asStateFlow()
    private val _progress = MutableStateFlow<SpeechProgress?>(null)
    val progress: StateFlow<SpeechProgress?> = _progress.asStateFlow()

    @Volatile
    private var activeUtteranceId: String? = null
    @Volatile
    private var activeText: String? = null

    init {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId == activeUtteranceId) {
                    _isSpeaking.value = true
                }
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                val text = activeText ?: return
                if (utteranceId == activeUtteranceId && start >= 0 && end >= start && end <= text.length) {
                    _progress.value = SpeechProgress(text = text, start = start, end = end)
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == activeUtteranceId) {
                    clearSpeakingState()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == activeUtteranceId) {
                    clearSpeakingState()
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == activeUtteranceId) {
                    clearSpeakingState()
                }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == activeUtteranceId) {
                    clearSpeakingState()
                }
            }
        })
    }

    override fun onInit(status: Int) {
        if (!initialized.isCompleted) initialized.complete(status == TextToSpeech.SUCCESS)
    }

    suspend fun speak(text: String, language: LanguageCode, rate: Float = 1f) {
        val trimmed = text.trim()
        require(trimmed.isNotBlank())
        check(initialized.await()) { "系统语音初始化失败。" }
        val locale = when (language) {
            LanguageCode.JAPANESE -> Locale.JAPAN
            LanguageCode.ENGLISH -> Locale.ENGLISH
            LanguageCode.CHINESE_SIMPLIFIED -> Locale.SIMPLIFIED_CHINESE
        }
        check(engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) {
            "设备尚未安装所需的系统语音。"
        }
        engine.language = locale
        engine.setSpeechRate(rate.coerceIn(0.5f, 2f))
        val utteranceId = UUID.randomUUID().toString()
        activeUtteranceId = utteranceId
        activeText = trimmed
        _speakingText.value = trimmed
        _isSpeaking.value = true
        _progress.value = null
        val status = engine.speak(trimmed, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            clearSpeakingState()
            error("朗读启动失败，请检查系统语音引擎。")
        }
    }

    fun stop() {
        clearSpeakingState()
        engine.stop()
    }

    private fun clearSpeakingState() {
        activeUtteranceId = null
        activeText = null
        _isSpeaking.value = false
        _speakingText.value = null
        _progress.value = null
    }
}
