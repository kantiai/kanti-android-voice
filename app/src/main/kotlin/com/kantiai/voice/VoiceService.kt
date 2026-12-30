package com.kantiai.voice

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.util.Log
import com.kantiai.voice.text.Line
import com.kantiai.voice.text.Script
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Kanti as a voice of the phone. Every app that uses Android's text to speech can speak with it, with no connection. */
class VoiceService : TextToSpeechService() {
    @Volatile private var ticket = 0L
    @Volatile private var halted = 0L

    override fun onCreate() {
        super.onCreate()
        // Never download or check the network from the system voice service.
        VoiceUpdates.start(this, network = false)
        // Load the voice and learn how fast this phone is before the first real sentence comes.
        thread(name = "kanti-warm") {
            Engine.open()
            Settings.rememberTiny(this)
            Engine.raw("Hello, I am ready.", Engine.ticket())
        }
    }

    // ---- languages: English, spoken as in the United States ----
    private fun english(lang: String?) = lang.equals("eng", true) || lang.equals("en", true)
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int = when {
        !english(lang) -> TextToSpeech.LANG_NOT_SUPPORTED
        country.equals("USA", true) || country.equals("US", true) -> TextToSpeech.LANG_COUNTRY_AVAILABLE
        else -> TextToSpeech.LANG_AVAILABLE
    }
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?) = onIsLanguageAvailable(lang, country, variant)
    override fun onGetLanguage() = arrayOf("eng", "USA", "")

    // ---- voices ----
    override fun onGetVoices(): List<android.speech.tts.Voice> = listOf(
        android.speech.tts.Voice(Engine.SYSTEM_NAME, Locale.US, android.speech.tts.Voice.QUALITY_NORMAL,
            android.speech.tts.Voice.LATENCY_LOW, false, emptySet())
    )
    override fun onIsValidVoiceName(name: String?) = if (name == Engine.SYSTEM_NAME) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    override fun onLoadVoice(name: String?) = onIsValidVoiceName(name)
    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? =
        if (english(lang)) Engine.SYSTEM_NAME else null

    // ---- speech ----
    override fun onStop() {
        val t = ticket
        halted = t
        Engine.stop(t)
    }

    private class Sound(val line: Line, val pcm: ShortArray)

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val mine = Engine.ticket()
        ticket = mine
        try {
            speak(request, callback, mine)
        } catch (e: Exception) {
            Log.e("Kanti", "Could not speak ${request.charSequenceText?.length} letters", e)      // never the text itself
            Engine.stop(mine)
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    private fun speak(request: SynthesisRequest, out: SynthesisCallback, mine: Long) {
        fun over() = halted >= mine
        Engine.open()
        val script = Script(request.charSequenceText?.toString() ?: "")
        val speed = (request.speechRate / 100f).coerceIn(0.2f, 6f)
        val pitch = (request.pitch / 100f).coerceIn(0.5f, 2f)
        if (out.start(Engine.RATE, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return

        val queue = ArrayBlockingQueue<Any>(3)
        fun put(x: Any) { while (!over() && !queue.offer(x, 200, TimeUnit.MILLISECONDS)) {} }
        val maker = thread(name = "kanti-make") {
            try {
                var quick = true
                for (i in script.sentences.indices) Engine.sentence {
                    for (line in script.lines(i, if (quick) Engine.firstLine() else Script.LONG)) {
                        if (over()) return@thread
                        put(Sound(line, Engine.say(line.say, mine) ?: return@thread))
                        quick = false
                    }
                }
                put(END)
            } catch (e: Exception) { put(e) }
        }

        var written = 0
        fun write(pcm: ShortArray): Boolean {
            val bytes = ByteArray(pcm.size * 2)
            for (i in pcm.indices) { bytes[2 * i] = pcm[i].toByte(); bytes[2 * i + 1] = (pcm[i].toInt() shr 8).toByte() }
            val most = out.maxBufferSize / 2 * 2
            var at = 0
            while (at < bytes.size) {
                val n = minOf(most, bytes.size - at)
                if (over() || out.audioAvailable(bytes, at, n) != TextToSpeech.SUCCESS) return false
                at += n; written += n / 2
            }
            return true
        }

        val block = Engine.RATE / 10
        Tempo().use { tempo ->
            tempo.set(speed, pitch)
            var heard = -1
            while (!over()) {
                val next = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                if (next === END) break
                if (next is Exception) throw next
                val sound = next as Sound
                if (sound.line.sentence != heard) {              // lets a reader app mark the sentence that is heard
                    heard = sound.line.sentence
                    if (android.os.Build.VERSION.SDK_INT >= 26) script.sentences[heard].let { out.rangeStart(written, it.start, it.end) }
                }
                // Only a short silence behind the last sentence: the app that asked decides what comes next.
                val last = heard == script.sentences.lastIndex && sound.line.pause != Script.CLAUSE
                for (part in arrayOf(sound.pcm, ShortArray(if (last) Engine.RATE / 5 else sound.line.pause * Engine.RATE / 1000))) {
                    var at = 0
                    while (at < part.size) {
                        val n = minOf(block, part.size - at)
                        if (!write(tempo.put(part, at, n, false))) { Engine.stop(mine); return }
                        at += n
                    }
                }
            }
            if (!over()) write(tempo.put(ShortArray(0), 0, 0, true))
        }
        maker.join(2000)
        if (!over()) out.done()
    }

    private companion object { val END = Any() }
}
