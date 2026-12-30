package com.kantiai.voice

import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt-in device checks for a local signed test feed. */
@RunWith(AndroidJUnit4::class)
class RemoteVoiceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val dir get() = File(app.createDeviceProtectedStorageContext().filesDir, "voices-v1")
    private fun launch() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test fun bothProcesses() {
        assumeTrue(args.containsKey("sample"))
        val expected = args.getString("sample")
        val version = args.getString("version")!!.toInt()
        if (args.containsKey("boundary")) {
            Engine.open()
            Engine.sentence {
                launch()
                val first = Engine.raw("Good morning.", Engine.ticket())!!
                assertTrue(first.size > 5000)
                val state = File(dir, "state")
                val limit = android.os.SystemClock.elapsedRealtime() + 15000
                while (android.os.SystemClock.elapsedRealtime() < limit) {
                    if (state.exists() && state.readLines().any { it.startsWith("current=") }) break
                    Thread.sleep(25)
                }
                assertTrue(state.readLines().any { it.startsWith("current=") })
                assertEquals(BUILTIN, Engine.version)
                assertArrayEquals(first, Engine.raw("Good morning.", Engine.ticket()))
            }
        } else if (!args.containsKey("serviceFirst")) launch()
        val ready = CountDownLatch(1)
        var status = -1
        val tts = TextToSpeech(app, { status = it; ready.countDown() }, app.packageName)
        val wav = File(app.cacheDir, "voice-check.wav")
        try {
            assertTrue(ready.await(20, TimeUnit.SECONDS))
            assertEquals(TextToSpeech.SUCCESS, status)
            assertEquals(Engine.SYSTEM_NAME, tts.voice.name)
            if (args.containsKey("serviceFirst")) launch()
            Engine.open()
            val text = "Good morning."
            val deadline = android.os.SystemClock.elapsedRealtime() + 20000
            while (Engine.version != version && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            assertEquals(version, Engine.version)
            val raw = Engine.raw(text, Engine.ticket())!!
            assertTrue(raw.size > 5000)
            fun bytes(a: ShortArray) = ByteBuffer.allocate(a.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                .apply { asShortBuffer().put(a) }.array()
            assertEquals(expected, sha256(bytes(raw)))
            val target = bytes(Engine.trim(raw) + ShortArray(Engine.RATE / 5))
            // The notification may reach the other process one sentence later.
            var audio: ByteArray
            do {
                val done = CountDownLatch(1)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) {}
                    override fun onDone(id: String) = done.countDown()
                    @Deprecated("") override fun onError(id: String) = done.countDown()
                })
                wav.delete()
                assertEquals(TextToSpeech.SUCCESS, tts.synthesizeToFile(text, Bundle(), wav, "check"))
                assertTrue(done.await(15, TimeUnit.SECONDS))
                val data = wav.readBytes()
                assertTrue(data.size > 10000)
                audio = data.copyOfRange(44, data.size)
                if (target.contentEquals(audio)) break
                Thread.sleep(100)
            } while (android.os.SystemClock.elapsedRealtime() < deadline)
            assertArrayEquals(target, audio)
        } finally {
            tts.shutdown()
            wav.delete()
        }
    }

    @Test fun interruptTrial() {
        assumeTrue(args.getString("interruptTrial") == "yes")
        // A second FileObserver on the same directory can replace the app's
        // observer. Read the atomic marker directly in this test process.
        val state = File(dir, "state")
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        launch()
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val p = Properties()
            state.inputStream().use { p.load(it) }
            if (p.containsKey("trial")) {
                android.util.Log.i("KantiVoice", "Test stopping during trial " + p.getProperty("trial"))
                Runtime.getRuntime().halt(77)
            }
            Thread.sleep(2)
        }
        fail("trial marker never observed")
    }
}
