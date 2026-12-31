package com.kantiai.voice

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.widget.Button
import android.widget.TextView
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

/** Opt-in device checks for a local signed test feed plus UI accessibility checks. */
@RunWith(AndroidJUnit4::class)
class RemoteVoiceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val dir get() = File(app.createDeviceProtectedStorageContext().filesDir, "voices-v1")
    private fun launch(): MainActivity = inst.startActivitySync(
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ) as MainActivity

    private fun launchSelection(text: String = "This is a calm paragraph read with Kanti so the reader stays open while checking voice updates. ".repeat(6)): SelectionActivity =
        inst.startActivitySync(
            Intent(app, SelectionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setAction(Intent.ACTION_PROCESS_TEXT)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        ) as SelectionActivity

    private fun verifySystemVoiceMatches(tts: TextToSpeech, wav: File, expectedSample: String, deadline: Long) {
        val text = "Good morning."
        val raw = Engine.raw(text, Engine.ticket())!!
        assertTrue(raw.size > 5000)
        fun bytes(a: ShortArray) = ByteBuffer.allocate(a.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            .apply { asShortBuffer().put(a) }.array()
        assertEquals(expectedSample, sha256(bytes(raw)))
        val target = bytes(Engine.trim(raw) + ShortArray(Engine.RATE / 5))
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
    }

    @Test fun homeOfferDeferAcceptRollbackAndAccessibility() {
        assumeTrue(args.containsKey("sample") && !args.containsKey("selectionUpdate"))
        val expected = args.getString("sample")!!
        val builtinSample = args.getString("builtinSample")
        val version = args.getString("version")!!.toInt()

        val activity = launch()
        try {
            // Wait for Home offer to appear without downloading the voice file.
            val offerDeadline = android.os.SystemClock.elapsedRealtime() + 20000
            var offerVisible = false
            while (!offerVisible && android.os.SystemClock.elapsedRealtime() < offerDeadline) {
                inst.runOnMainSync {
                    offerVisible = activity.findViewById<View>(R.id.voice_offer).visibility == View.VISIBLE
                }
                if (!offerVisible) Thread.sleep(50)
            }
            assertTrue("Expected calm Home offer", offerVisible)
            assertEquals(BUILTIN, Engine.version)
            assertEquals(0, dir.listFiles()?.count { it.extension == "ktv" } ?: 0)

            // Verify TalkBack labels, live regions and minimum touch targets.
            inst.runOnMainSync {
                val offerText = activity.findViewById<TextView>(R.id.voice_offer_text)
                val updateBtn = activity.findViewById<Button>(R.id.voice_update)
                val notNowBtn = activity.findViewById<Button>(R.id.voice_not_now)
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, offerText.accessibilityLiveRegion)
                assertTrue(offerText.text.contains(voiceLabel(version)))
                assertTrue(offerText.text.contains(voiceSize(KTV_BYTES)))
                assertTrue(updateBtn.contentDescription.toString().startsWith(updateBtn.text.toString()))
                assertTrue(notNowBtn.contentDescription.toString().startsWith(notNowBtn.text.toString()))
                val minPx = (48 * activity.resources.displayMetrics.density).toInt()
                assertTrue(updateBtn.height >= minPx)
                assertTrue(notNowBtn.height >= minPx)
                assertTrue(updateBtn.width > 0 && notNowBtn.width > 0)
            }

            // Defer with Not now: hides Home offer, keeps current voice, stays under voice settings.
            inst.runOnMainSync { activity.findViewById<Button>(R.id.voice_not_now).performClick() }
            val deferDeadline = android.os.SystemClock.elapsedRealtime() + 10000
            var deferredUi = false
            while (!deferredUi && android.os.SystemClock.elapsedRealtime() < deferDeadline) {
                inst.runOnMainSync {
                    deferredUi = activity.findViewById<View>(R.id.voice_offer).visibility == View.GONE &&
                        activity.findViewById<View>(R.id.voice_manage_update).visibility == View.VISIBLE
                }
                if (!deferredUi) Thread.sleep(50)
            }
            assertTrue("Expected deferred update under voice settings", deferredUi)
            assertEquals(BUILTIN, Engine.version)

            // Accept from voice settings: downloads, verifies, activates in both processes, offers rollback.
            val ready = CountDownLatch(1)
            var status = -1
            val tts = TextToSpeech(app, { status = it; ready.countDown() }, app.packageName)
            val wav = File(app.cacheDir, "voice-check.wav")
            try {
                assertTrue(ready.await(20, TimeUnit.SECONDS))
                assertEquals(TextToSpeech.SUCCESS, status)
                assertEquals(Engine.SYSTEM_NAME, tts.voice.name)

                inst.runOnMainSync { activity.findViewById<Button>(R.id.voice_manage_update).performClick() }
                val deadline = android.os.SystemClock.elapsedRealtime() + 20000
                while (Engine.version != version && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
                assertEquals(version, Engine.version)

                var rollbackVisible = false
                while (!rollbackVisible && android.os.SystemClock.elapsedRealtime() < deadline) {
                    inst.runOnMainSync {
                        val rb = activity.findViewById<Button>(R.id.voice_rollback)
                        rollbackVisible = rb.visibility == View.VISIBLE &&
                            rb.contentDescription.toString().startsWith(rb.text.toString())
                    }
                    if (!rollbackVisible) Thread.sleep(50)
                }
                assertTrue("Expected Go back to the previous voice button", rollbackVisible)

                verifySystemVoiceMatches(tts, wav, expected, deadline)

                if (args.getString("skipRollback") != "yes") {
                    // Roll back to previous voice offline and confirm :voice process switches back too.
                    inst.runOnMainSync { activity.findViewById<Button>(R.id.voice_rollback).performClick() }
                    val rbDeadline = android.os.SystemClock.elapsedRealtime() + 15000
                    while (Engine.version != BUILTIN && android.os.SystemClock.elapsedRealtime() < rbDeadline) Thread.sleep(50)
                    assertEquals(BUILTIN, Engine.version)
                    if (builtinSample != null) {
                        verifySystemVoiceMatches(tts, wav, builtinSample, rbDeadline)
                    }
                }
            } finally {
                tts.shutdown()
                wav.delete()
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }

    @Test fun rollbackOfflineInBothProcesses() {
        assumeTrue(args.getString("rollbackOnly") == "yes")
        val builtinSample = args.getString("builtinSample")!!
        val activity = launch()
        val ready = CountDownLatch(1)
        var status = -1
        val tts = TextToSpeech(app, { status = it; ready.countDown() }, app.packageName)
        val wav = File(app.cacheDir, "voice-rb.wav")
        try {
            assertTrue(ready.await(20, TimeUnit.SECONDS))
            assertEquals(TextToSpeech.SUCCESS, status)
            val deadline = android.os.SystemClock.elapsedRealtime() + 15000
            var rbVisible = false
            while (!rbVisible && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    rbVisible = activity.findViewById<View>(R.id.voice_rollback).visibility == View.VISIBLE
                }
                if (!rbVisible) Thread.sleep(50)
            }
            assertTrue("Expected rollback button before offline rollback", rbVisible)
            inst.runOnMainSync { activity.findViewById<Button>(R.id.voice_rollback).performClick() }
            while (Engine.version != BUILTIN && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            assertEquals(BUILTIN, Engine.version)
            verifySystemVoiceMatches(tts, wav, builtinSample, deadline)
        } finally {
            tts.shutdown()
            wav.delete()
            inst.runOnMainSync { activity.finish() }
        }
    }

    @Test fun selectionOfferNotNowHidesBothPlaces() {
        assumeTrue(args.getString("selectionDefer") == "yes")
        val version = args.getString("version")!!.toInt()
        val sel = launchSelection()
        var home: MainActivity? = null
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 20000
            var visible = false
            while (!visible && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    visible = sel.findViewById<View>(R.id.voice_offer).visibility == View.VISIBLE
                }
                if (!visible) Thread.sleep(50)
            }
            assertTrue("Expected voice offer in Read with Kanti", visible)
            assertEquals(BUILTIN, Engine.version)
            assertEquals(0, dir.listFiles()?.count { it.extension == "ktv" } ?: 0)

            inst.runOnMainSync {
                val offerText = sel.findViewById<TextView>(R.id.voice_offer_text)
                val updateBtn = sel.findViewById<Button>(R.id.voice_update)
                val notNowBtn = sel.findViewById<Button>(R.id.voice_not_now)
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, offerText.accessibilityLiveRegion)
                assertTrue(offerText.text.contains(voiceLabel(version)))
                assertTrue(offerText.text.contains(voiceSize(KTV_BYTES)))
                assertTrue(updateBtn.contentDescription.toString().startsWith(updateBtn.text.toString()))
                assertTrue(notNowBtn.contentDescription.toString().startsWith(notNowBtn.text.toString()))
                val minPx = (48 * sel.resources.displayMetrics.density).toInt()
                assertTrue(updateBtn.height >= minPx)
                assertTrue(notNowBtn.height >= minPx)
                notNowBtn.performClick()
            }

            var hiddenInSelection = false
            while (!hiddenInSelection && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    hiddenInSelection = sel.findViewById<View>(R.id.voice_offer).visibility == View.GONE
                }
                if (!hiddenInSelection) Thread.sleep(50)
            }
            assertTrue("Not now should hide offer in Read with Kanti", hiddenInSelection)
            assertEquals(0, dir.listFiles()?.count { it.extension == "ktv" } ?: 0)

            home = launch()
            var hiddenOnHome = false
            while (!hiddenOnHome && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    hiddenOnHome = home!!.findViewById<View>(R.id.voice_offer).visibility == View.GONE &&
                        home!!.findViewById<View>(R.id.voice_manage_update).visibility == View.VISIBLE
                }
                if (!hiddenOnHome) Thread.sleep(50)
            }
            assertTrue("Not now in Read with Kanti should also hide offer on Home", hiddenOnHome)
            assertEquals(BUILTIN, Engine.version)
        } finally {
            inst.runOnMainSync {
                Reader.quiet()
                home?.finish()
                sel.finish()
            }
        }
    }

    @Test fun selectionOfferUpdateInstallsAndHidesBothPlaces() {
        assumeTrue(args.getString("selectionUpdate") == "yes")
        val version = args.getString("version")!!.toInt()
        val expected = args.getString("sample")!!
        val sel = launchSelection()
        var home: MainActivity? = null
        val ready = CountDownLatch(1)
        var status = -1
        val tts = TextToSpeech(app, { status = it; ready.countDown() }, app.packageName)
        val wav = File(app.cacheDir, "voice-sel.wav")
        try {
            assertTrue(ready.await(20, TimeUnit.SECONDS))
            assertEquals(TextToSpeech.SUCCESS, status)
            val deadline = android.os.SystemClock.elapsedRealtime() + 25000
            var visible = false
            while (!visible && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    visible = sel.findViewById<View>(R.id.voice_offer).visibility == View.VISIBLE
                }
                if (!visible) Thread.sleep(50)
            }
            assertTrue("Expected voice offer in Read with Kanti", visible)
            assertEquals(0, dir.listFiles()?.count { it.extension == "ktv" } ?: 0)

            inst.runOnMainSync { sel.findViewById<Button>(R.id.voice_update).performClick() }
            while (Engine.version != version && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            assertEquals(version, Engine.version)

            var hiddenInSelection = false
            while (!hiddenInSelection && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    hiddenInSelection = sel.findViewById<View>(R.id.voice_offer).visibility == View.GONE
                }
                if (!hiddenInSelection) Thread.sleep(50)
            }
            assertTrue("Update should hide offer in Read with Kanti", hiddenInSelection)

            verifySystemVoiceMatches(tts, wav, expected, deadline)

            home = launch()
            var homeClean = false
            while (!homeClean && android.os.SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    homeClean = home!!.findViewById<View>(R.id.voice_offer).visibility == View.GONE &&
                        home!!.findViewById<View>(R.id.voice_rollback).visibility == View.VISIBLE
                }
                if (!homeClean) Thread.sleep(50)
            }
            assertTrue("Home should hide offer and show rollback after Read with Kanti update", homeClean)
        } finally {
            tts.shutdown()
            wav.delete()
            inst.runOnMainSync {
                Reader.quiet()
                home?.finish()
                sel.finish()
            }
        }
    }

    @Test fun afterCrashUsesBuiltinAndQuarantines() {
        assumeTrue(args.getString("afterCrash") == "yes")
        val activity = launch()
        try {
            val deadline = android.os.SystemClock.elapsedRealtime() + 15000
            val state = File(dir, "state")
            var recovered = false
            while (!recovered && android.os.SystemClock.elapsedRealtime() < deadline) {
                if (state.exists()) {
                    val p = Properties()
                    state.inputStream().use { p.load(it) }
                    recovered = !p.containsKey("trial") && p.containsKey("bad." + args.getString("quarantined"))
                }
                if (!recovered) Thread.sleep(50)
            }
            assertTrue("Expected recovery and quarantine after trial crash", recovered)
            assertEquals(BUILTIN, Engine.version)
            inst.runOnMainSync {
                assertEquals(View.GONE, activity.findViewById<View>(R.id.voice_offer).visibility)
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }

    @Test fun firstInstallCleanAndLargeTypeFits() {
        val activity = launch()
        try {
            inst.runOnMainSync {
                val cfg = Configuration(activity.resources.configuration).apply { fontScale = 2.0f }
                val large = activity.createConfigurationContext(cfg)
                val widthPx = (360 * large.resources.displayMetrics.density).toInt()
                val heightPx = (640 * large.resources.displayMetrics.density).toInt()

                val inflated = android.view.LayoutInflater.from(large).inflate(R.layout.main, null)
                inflated.findViewById<View>(R.id.voice_offer).visibility = View.VISIBLE
                inflated.findViewById<TextView>(R.id.voice_offer_text).text =
                    large.getString(R.string.voice_ready, voiceLabel(10002), voiceSize(KTV_BYTES))
                inflated.findViewById<View>(R.id.voice_manage).visibility = View.VISIBLE
                inflated.findViewById<View>(R.id.voice_manage_update).visibility = View.VISIBLE
                inflated.findViewById<View>(R.id.voice_rollback).visibility = View.VISIBLE
                inflated.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                inflated.layout(0, 0, widthPx, inflated.measuredHeight)
                val updateBtn = inflated.findViewById<Button>(R.id.voice_update)
                val notNowBtn = inflated.findViewById<Button>(R.id.voice_not_now)
                val rollbackBtn = inflated.findViewById<Button>(R.id.voice_rollback)
                assertTrue(updateBtn.measuredWidth > 0 && updateBtn.measuredHeight > 0)
                assertTrue(notNowBtn.measuredWidth > 0 && notNowBtn.measuredHeight > 0)
                assertTrue(rollbackBtn.measuredWidth > 0 && rollbackBtn.measuredHeight > 0)
                assertTrue(updateBtn.right <= widthPx && notNowBtn.right <= widthPx)
                assertTrue(rollbackBtn.right <= widthPx)

                // Also verify Read with Kanti layout at 2.0x text scale with offer visible.
                val read = android.view.LayoutInflater.from(large).inflate(R.layout.read, null)
                read.findViewById<View>(R.id.voice_offer).visibility = View.VISIBLE
                read.findViewById<TextView>(R.id.voice_offer_text).text =
                    large.getString(R.string.voice_ready, voiceLabel(10002), voiceSize(KTV_BYTES))
                read.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
                )
                read.layout(0, 0, widthPx, heightPx)
                val readUpdate = read.findViewById<Button>(R.id.voice_update)
                val readNotNow = read.findViewById<Button>(R.id.voice_not_now)
                val readText = read.findViewById<View>(R.id.text)
                assertTrue(readUpdate.measuredWidth > 0 && readUpdate.measuredHeight > 0)
                assertTrue(readNotNow.measuredWidth > 0 && readNotNow.measuredHeight > 0)
                assertTrue(readUpdate.right <= widthPx && readNotNow.right <= widthPx)
                assertTrue("Reading text area must stay visible at 2.0x scale", readText.measuredHeight > 0)
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }

    @Test fun interruptTrial() {
        assumeTrue(args.getString("interruptTrial") == "yes")
        val state = File(dir, "state")
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        val activity = launch()
        var triggered = false
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (state.exists()) {
                val p = Properties()
                state.inputStream().use { p.load(it) }
                if (!triggered && p.containsKey("pending")) {
                    triggered = true
                    VoiceUpdates.install(app)
                }
                if (p.containsKey("trial")) {
                    android.util.Log.i("KantiVoice", "Test stopping during trial " + p.getProperty("trial"))
                    Runtime.getRuntime().halt(77)
                }
            }
            Thread.sleep(2)
        }
        inst.runOnMainSync { activity.finish() }
        fail("trial marker never observed")
    }
}
