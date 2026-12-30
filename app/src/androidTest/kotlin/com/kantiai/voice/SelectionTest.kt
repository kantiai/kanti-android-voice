package com.kantiai.voice

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SelectionTest {
    private val i = InstrumentationRegistry.getInstrumentation()

    private fun intent() = Intent(i.targetContext, SelectionActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .setAction(Intent.ACTION_PROCESS_TEXT).setType("text/plain")

    private fun listen(words: String, fixed: Boolean) {
        val sound = CountDownLatch(1)
        var heard = 0L
        val watch = object : Reader.Watcher {
            override fun onLevel(level: Float) {
                if (heard == 0L && level > 0.05f && Reader.reading?.text == words) {
                    heard = SystemClock.elapsedRealtime()
                    sound.countDown()
                }
            }
        }
        i.runOnMainSync { Reader.watch(watch) }
        val start = SystemClock.elapsedRealtime()
        val screen = i.startActivitySync(intent()
            .putExtra(Intent.EXTRA_PROCESS_TEXT, words)
            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, fixed)
            .putExtra(Intent.EXTRA_TEXT, "https://example.invalid/ignore"))
        try {
            assertTrue("No speech samples", sound.await(10, TimeUnit.SECONDS))
            Log.i("KantiTest", "${words.length} characters to first sound callback in ${heard - start} ms")
            i.runOnMainSync {
                assertTrue(Reader.playing)
                assertEquals(words, Reader.script?.text)
                assertTrue(Reader.input!!.selection)
                assertNull(Reader.input!!.page)
                assertTrue(Reader.input!!.links.isEmpty())
                assertTrue(screen.findViewById<android.view.View>(R.id.stop).performClick())
                assertFalse(Reader.playing)
            }
        } finally {
            i.runOnMainSync { Reader.unwatch(watch); screen.finish() }
        }
    }

    @Test fun addressIsSpoken() = listen("https://example.org/notes", true)

    @Test fun longEditableSelection() = listen("First sentence. This is a long email. ".repeat(3000).take(100000), false)

    @Test fun wrongExtraCannotReadPreviousText() {
        val screen = i.startActivitySync(intent().putExtra(Intent.EXTRA_PROCESS_TEXT, 123)
            .putExtra(Intent.EXTRA_TEXT, "https://example.invalid/ignore"))
        try {
            val failed = CountDownLatch(1)
            val watch = object : Reader.Watcher {
                override fun onReader() { if (Reader.state is Reader.State.Failed) failed.countDown() }
            }
            i.runOnMainSync { Reader.watch(watch) }
            try {
                assertTrue(failed.await(5, TimeUnit.SECONDS))
                i.runOnMainSync {
                    assertFalse(Reader.playing)
                    assertEquals("", Reader.input?.text)
                }
            } finally { i.runOnMainSync { Reader.unwatch(watch) } }
        } finally { i.runOnMainSync { screen.finish() } }
    }

    @Test fun cancellationDiscardsQueuedReadings() {
        i.runOnMainSync {
            Reader.attach(i.targetContext)
            repeat(40) { Reader.open("This is request number $it.", null, true) }
            Reader.cancel()
        }
        SystemClock.sleep(600)
        i.runOnMainSync {
            assertFalse(Reader.playing)
            assertFalse(Reader.state == Reader.State.Preparing)
        }
    }
}
