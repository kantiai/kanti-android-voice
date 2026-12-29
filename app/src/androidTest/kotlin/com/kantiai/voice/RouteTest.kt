package com.kantiai.voice

import android.content.BroadcastReceiver
import android.content.Intent
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RouteTest {
    /** Exercise the actual receiver even on an emulator without a wired audio device. */
    @Test fun unplugPausesReading() {
        val i = InstrumentationRegistry.getInstrumentation()
        val app = i.targetContext
        val activity = i.startActivitySync(Intent(app, ReadActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "This sentence should stop when the headphones come out. ".repeat(8)))
        try {
            val limit = System.nanoTime() + 10_000_000_000L
            var started = false
            while (!started && System.nanoTime() < limit) {
                Thread.sleep(100)
                i.runOnMainSync { started = Reader.playing }
            }
            assertTrue(started)
            Thread.sleep(600)
            i.runOnMainSync {
                val service = ReadingService()
                val receiver = ReadingService::class.java.getDeclaredField("unplugged")
                    .apply { isAccessible = true }.get(service) as BroadcastReceiver
                assertTrue(Reader.playing)
                receiver.onReceive(app, Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
                assertFalse(Reader.playing)
            }
        } finally {
            i.runOnMainSync { Reader.quiet(); activity.finish() }
        }
    }
}
