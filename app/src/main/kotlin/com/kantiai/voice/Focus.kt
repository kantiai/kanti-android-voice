package com.kantiai.voice

import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Keep the listener identity stable for abandonAudioFocus on Nougat. */
@Suppress("DEPRECATION")
internal class Focus(private val audio: AudioManager, private val gain: Int, callback: (Int) -> Unit) {
    private val listener = AudioManager.OnAudioFocusChangeListener(callback)
    private val request = if (Build.VERSION.SDK_INT >= 26)
        AudioFocusRequest.Builder(gain).setAudioAttributes(Player.SPEECH).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper())).build() else null

    fun take(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= 26) audio.requestAudioFocus(request!!)
            else audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, gain)
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun drop() {
        if (Build.VERSION.SDK_INT >= 26) audio.abandonAudioFocusRequest(request!!)
        else audio.abandonAudioFocus(listener)
    }
}
