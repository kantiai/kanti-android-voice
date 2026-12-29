package com.kantiai.voice

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech

/** Answers the questions of Android's voice settings: is the voice there, and what is a good sample? The voice is part of the app, so it always is. */
class VoiceDataActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val answer = Intent()
        when (intent?.action) {
            "android.speech.tts.engine.GET_SAMPLE_TEXT" -> setResult(TextToSpeech.LANG_AVAILABLE, answer.putExtra("sampleText", getString(R.string.type_first)))
            else -> setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, answer
                .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, arrayListOf("eng-USA"))
                .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, arrayListOf()))
        }
        finish()
    }
}
