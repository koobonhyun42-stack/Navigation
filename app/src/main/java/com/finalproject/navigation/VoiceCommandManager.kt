package com.finalproject.navigation

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

class VoiceCommandManager(
    private val context: Context,
    private val onCommandReceived: (Command) -> Unit
) {
    enum class Command {
        START,
        PAUSE,
        STATUS,
        UNKNOWN
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false

    companion object {
        private const val TAG = "VoiceCommand"
    }

    init {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(createListener())
            }
        } else {
            Log.w(TAG, "이 기기에서 SpeechRecognizer를 사용할 수 없습니다.")
        }
    }

    fun startListening() {
        val recognizer = speechRecognizer ?: return

        if (isListening) {
            recognizer.cancel()
            isListening = false
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

        try {
            isListening = true
            recognizer.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            Log.e(TAG, "음성 명령 인식 시작 실패", e)
        }
    }

    fun stopListening() {
        speechRecognizer?.stopListening()
        isListening = false
    }

    private fun createListener() = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            isListening = false
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val spokenText = matches.joinToString(" ").lowercase()

            Log.d(TAG, "인식된 음성 후보: $matches")

            val command = when {
                spokenText.contains("시작") -> Command.START
                spokenText.contains("정지") || spokenText.contains("멈춰") -> Command.PAUSE
                spokenText.contains("상태") || spokenText.contains("정보") -> Command.STATUS
                else -> Command.UNKNOWN
            }

            onCommandReceived(command)
        }

        override fun onError(error: Int) {
            isListening = false
            Log.w(TAG, "음성 인식 오류 코드: $error")
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    fun destroy() {
        isListening = false
        speechRecognizer?.destroy()
        speechRecognizer = null
    }
}