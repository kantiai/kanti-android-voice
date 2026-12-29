package com.kantiai.voice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread
import kotlin.random.Random

/** The engine on Android makes the same samples as on a computer, also after it was stopped in the middle many times. */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val files = InstrumentationRegistry.getInstrumentation().context.assets
    private fun rows(name: String) = files.open(name).reader().readLines().filter { it.isNotBlank() }
    private val sentences by lazy { rows("sentences.txt") }

    @Before fun open() = Engine.open()

    /** The check of the published reference: FNV-1a over the bytes, low byte first. */
    private fun fnv(pcm: ShortArray): Long {
        var h = 2166136261L
        for (s in pcm) for (b in intArrayOf(s.toInt() and 255, s.toInt() shr 8 and 255)) h = ((h xor b.toLong()) * 16777619L) and 0xFFFFFFFFL
        return h
    }
    private fun row(i: Int, pcm: ShortArray) = "${i + 1} ${pcm.size} ${fnv(pcm)}"
    @Test fun tiny() {
        val want = rows("expected-tiny.txt")
        assertEquals(50, want.size)
        var samples = 0L; val began = System.nanoTime()
        val got = sentences.mapIndexed { i, s -> row(i, Engine.raw(s, Engine.ticket())!!.also { samples += it.size }) }
        val took = (System.nanoTime() - began) / 1e9
        assertEquals(want, got)
        Log.i("KantiTest", "Tiny: 50 of 50 the same. %.1f s of speech in %.1f s, %.1f times real time".format(samples / 24000.0, took, samples / 24000.0 / took))
    }

    @Test fun sameAfterManyStops() {
        val r = Random(3); val times = ArrayList<Double>(); var stopped = 0
        repeat(120) {
            val t = Engine.ticket()
            var out: ShortArray? = ShortArray(0); var left = 0L
            val work = thread { out = Engine.raw(sentences[r.nextInt(50)] + " " + sentences[r.nextInt(50)], t); left = System.nanoTime() }
            Thread.sleep(r.nextLong(1, 60))
            val asked = System.nanoTime()
            Engine.stop(t); work.join()
            if (out == null) { stopped++; times += (left - asked) / 1e6 }
        }
        times.sort()
        assertTrue("Only $stopped stops hit a sentence", stopped > 40)
        Log.i("KantiTest", "$stopped stops in the middle: half within %.1f ms, the slowest %.1f ms".format(times[times.size / 2], times.last()))
        assertTrue(times.last() < 100)
        tiny()
    }

    @Test fun oddText() {
        for (s in listOf("", " ", ".", "...", "?!", "a", "0", "-", "'", "$", "x".repeat(5000), "a ".repeat(3000), "1".repeat(400), "\u00E9\u4F60", "%s%n%d"))
            assertNotNull("${s.take(9)}", Engine.raw(s, Engine.ticket()))
    }
}
