package com.kantiai.voice

import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Kanti through Android's own TextToSpeech, the way any other app uses it. */
@RunWith(AndroidJUnit4::class)
class SystemVoiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var tts: TextToSpeech
    private val events = LinkedBlockingQueue<String>()

    @Before fun connect() {
        val ready = CountDownLatch(1); var status = -9
        tts = TextToSpeech(context, { status = it; ready.countDown() }, "com.kantiai.voice")
        assertTrue(ready.await(30, TimeUnit.SECONDS)); assertEquals(TextToSpeech.SUCCESS, status)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { events += "start $id" }
            override fun onDone(id: String) { events += "done $id" }
            override fun onStop(id: String, cut: Boolean) { events += "stop $id" }
            override fun onRangeStart(id: String, from: Int, to: Int, frame: Int) { events += "range $from $to" }
            @Deprecated("") override fun onError(id: String) { events += "error $id" }
        })
    }
    @After fun close() = tts.shutdown()
    private fun wait(what: String, seconds: Long = 40): List<String> {
        val seen = ArrayList<String>()
        while (true) { val e = events.poll(seconds, TimeUnit.SECONDS) ?: throw AssertionError("No $what, only $seen"); seen += e; if (e == what) return seen; assertTrue(e, !e.startsWith("error")) }
    }
    private fun file(text: String, name: String): ByteArray {
        val f = File(context.cacheDir, "$name.wav"); f.delete()
        assertEquals(TextToSpeech.SUCCESS, tts.synthesizeToFile(text, Bundle(), f, name)); wait("done $name")
        return f.readBytes().also { f.delete() }
    }

    @Test fun offered() {
        assertTrue(tts.engines.any { it.name == "com.kantiai.voice" && it.label == "Kanti Voice" })
        assertEquals(setOf("en-us-kanti-tiny"), tts.voices.map { it.name }.toSet())
        assertTrue(tts.voices.none { it.isNetworkConnectionRequired })
        assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, tts.isLanguageAvailable(Locale.US))
        assertTrue(tts.setLanguage(Locale.UK) >= TextToSpeech.LANG_AVAILABLE)
        assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, tts.isLanguageAvailable(Locale.FRANCE))
        assertTrue(tts.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE)
        assertEquals("en-us-kanti-tiny", tts.voice.name)
        assertTrue(TextToSpeech.getMaxSpeechInputLength() >= 4000)
        assertEquals("com.kantiai.voice", context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage("com.kantiai.voice"), 0).single().serviceInfo.packageName)
    }

    @Test fun speaksAndMarksSentences() {
        val text = "This is the first sentence. This is the second one."
        assertEquals(TextToSpeech.SUCCESS, tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "a"))
        val seen = wait("done a")
        assertEquals("start a", seen.first())
        assertEquals(listOf("range 0 27", "range 28 51"), seen.filter { it.startsWith("range") })
    }

    @Test fun tinyFile() {
        val voice = tts.voices.single()
        assertEquals(TextToSpeech.SUCCESS, tts.setVoice(voice))
        assertTrue(file("Good morning. It is a quarter past nine.", voice.name).size in 80_000..300_000)
        assertTrue(file("", "empty").size < 5000)
        assertTrue(file("\uD83D\uDE00 \u4F60\u597D", "emoji").size < 5000)
    }

    @Test fun rate() {
        val text = "The quick brown fox jumps over the lazy dog, and then it goes home to sleep."
        val normal = file(text, "normal").size
        tts.setSpeechRate(2f); val fast = file(text, "fast").size
        tts.setSpeechRate(0.5f); val slow = file(text, "slow").size
        Log.i("KantiTest", "file sizes at speed 1, 2 and 0.5: $normal $fast $slow")
        assertTrue(fast in (normal * 0.42).toInt()..(normal * 0.58).toInt() && slow in (normal * 1.7).toInt()..(normal * 2.3).toInt())
    }

    @Test fun stops() {
        val times = ArrayList<Double>()
        repeat(12) { i ->
            tts.speak("This is a rather long sentence that goes on for some time, so that there is something to stop. ".repeat(5), TextToSpeech.QUEUE_FLUSH, null, "s$i")
            wait("start s$i"); Thread.sleep(500L + i * 90)
            Log.i("KantiTest", "STOP ${System.currentTimeMillis()}")           // for tools/capture: when the sound really ended
            val asked = System.nanoTime(); tts.stop(); wait("stop s$i"); times += (System.nanoTime() - asked) / 1e6
            Thread.sleep(500)
        }
        times.sort()
        Log.i("KantiTest", "stop() to onStop: half within %.0f ms, the slowest %.0f ms".format(times[6], times.last()))
        assertTrue("$times", times.last() < 100)
        tts.speak("Still here.", TextToSpeech.QUEUE_FLUSH, null, "z"); wait("done z")
    }

    @Test fun queue() {
        for (i in 0..5) tts.speak("Number $i.", TextToSpeech.QUEUE_ADD, null, "q$i")
        val seen = wait("done q5")
        assertEquals((0..5).map { "done q$it" }, seen.filter { it.startsWith("done") })
    }

    @Test fun longestText() {
        val text = "It was a long day and nobody wanted to go home yet. ".repeat(75).trim()
        assertTrue(text.length in 3800..4000)
        assertTrue(file(text, "long").size > 24000 * 2 * 150)
    }
}
