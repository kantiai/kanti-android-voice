package com.kantiai.voice

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kantiai.voice.text.Script
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PlayerTest : Player.Listener {
    private val i = InstrumentationRegistry.getInstrumentation()
    private val events = LinkedBlockingQueue<String>()
    private var loudest = 0f
    override fun onSentence(index: Int) { events += "$index" }
    override fun onLevel(level: Float) { loudest = maxOf(loudest, level) }
    override fun onEnd() { events += "end" }
    override fun onError(problem: Exception) { events += "error $problem" }
    private lateinit var player: Player
    private fun ui(f: () -> Unit) = i.runOnMainSync(f)
    private fun next(seconds: Long = 15) = events.poll(seconds, TimeUnit.SECONDS)

    @Before fun open() { Engine.open(); player = Player(this) }

    @Test fun readsInOrder() {
        ui { player.play(Script("One. Two is next. \u4F60\u597D. Then three!"), 0) }
        assertEquals(listOf("0", "1", "3", "end"), List(4) { next() })
        assertFalse(player.active); assertTrue("$loudest", loudest > 0.2f)
    }
    @Test fun startsInTheMiddle() { ui { player.play(Script("One. Two. Three."), 2) }; assertEquals(listOf("2", "end"), List(2) { next() }) }

    @Test fun pausesAndGoesOn() {
        ui { player.play(Script("This is one sentence of some length. And this is another."), 0) }
        assertEquals("0", next()); Thread.sleep(400)
        ui { player.pause() }
        assertEquals(null, next(4)); assertTrue(player.active && player.paused)
        ui { player.resume() }
        assertEquals("1", next()); assertEquals("end", next())
    }
    @Test fun stopIsFinal() {
        repeat(30) { n -> ui { player.play(Script("Sentence number $n is long enough. Then another."), 0) }; Thread.sleep(n * 13L); ui { player.stop() } }
        i.waitForIdleSync(); events.clear()
        assertEquals(null, next(2))
        ui { player.play(Script("Good."), 0) }; assertEquals("0", next()); assertEquals("end", next())
    }

    /** The speaker is closed by one thread while the other one controls it. A busy phone makes this much more likely. */
    @Test fun controlsNeverMeetAClosedSpeaker() {
        val busy = java.util.concurrent.atomic.AtomicBoolean(true)
        val load = List(3) { kotlin.concurrent.thread { var x = 1.0; while (busy.get()) x = kotlin.math.sqrt(x + 1) } }
        try {
            val r = kotlin.random.Random(5); val text = Script("Hi. Go on then."); val short = Script("Hi.")
            repeat(150) { n ->
                ui { player.play(if (n % 2 == 0) text else short, 0) }
                Thread.sleep(r.nextLong(0, 90)); ui { player.pause() }
                Thread.sleep(r.nextLong(0, 40)); if (n % 3 == 0) ui { player.resume() }
                if (n % 5 == 0) Thread.sleep(r.nextLong(200, 700))
                ui { player.pause(); player.resume(); player.stop() }
            }
        } finally { busy.set(false); load.forEach { it.join() } }
        i.waitForIdleSync(); assertTrue("$events", events.none { it.startsWith("error") })
    }

    @Test fun stopsAndPausesAtOnce() {
        val text = Script("This is a rather long sentence that goes on for some time, so that there is something to stop.")
        repeat(12) { n ->
            ui { player.play(text, 0) }; assertEquals("0", next()); Thread.sleep(400L + n * 90)
            ui { Log.i("KantiTest", "STOP ${System.currentTimeMillis()}"); if (n < 6) player.pause() else player.stop() }
            Thread.sleep(500); ui { player.stop() }; events.clear()
        }
    }

    /**
     * Every line of a real book is made, none is empty or cut, and it is made much faster than it is heard.
     * The sound with the pauses, as it goes to the speaker, is never quiet for more than 400 ms.
     */
    @Test fun wholeBook() {
        val s = Script(i.context.assets.open("book.txt").reader().readText())
        var samples = 0L; var worst = 99.0; var still = 0; var longest = 0; var where = ""; val began = System.nanoTime()
        for (k in s.sentences.indices) for (line in s.lines(k)) {
            val t = System.nanoTime(); val pcm = Engine.say(line.say, Engine.ticket())!!
            val sec = pcm.size / 24000.0
            assertTrue("${line.say} is $sec s", sec > line.say.length / 60.0 && sec < 15.7)
            for (at in 0..pcm.size - 120 step 120) {
                var sum = 0.0; for (j in at until at + 120) sum += pcm[j].toDouble() * pcm[j]
                if (sum / 120 > 45.0 * 45.0) { if (still > longest && samples + at > 12000) { longest = still; where = line.say }; still = 0 } else still += 5
            }
            still += line.pause
            samples += pcm.size; if (sec > 1) worst = minOf(worst, sec / ((System.nanoTime() - t) / 1e9))
        }
        val took = (System.nanoTime() - began) / 1e9
        assertTrue("quiet for $longest ms at: $where", longest <= 400)
        Log.i("KantiTest", "Tiny: the book is %.0f s of speech, made in %.0f s, %.1f times real time, the slowest line %.1f times, longest quiet %d ms".format(samples / 24000.0, took, samples / 24000.0 / took, worst, longest))
    }

    /** Playing the Home sample while a reading plays must stop cleanly and let reading resume 20 times in a row. */
    @Test fun sampleWhileReadingResumesCleanly() {
        val app = i.targetContext
        val longText = (1..30).joinToString(" ") { "Sentence number $it continues the chapter along the quiet river bank." }
        var levelSeen = false
        val watcher = object : Reader.Watcher {
            override fun onLevel(level: Float) { if (level > 0.02f) levelSeen = true }
        }
        ui {
            Reader.attach(app)
            Reader.watch(watcher)
            Reader.open(longText, "Chapter One", false)
        }
        val activity = i.startActivitySync(
            android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        try {
            val startLimit = System.nanoTime() + 10_000_000_000L
            while (!levelSeen && System.nanoTime() < startLimit) Thread.sleep(50)
            assertTrue("Expected initial reading audio", levelSeen)

            repeat(20) { round ->
                // Tap sample play while Reader is playing.
                ui { activity.findViewById<android.view.View>(R.id.say).performClick() }
                Thread.sleep(220L + (round % 4) * 60L)
                // Stop sample on half the rounds, let it run into resume on the other half.
                if (round % 2 == 0) {
                    ui { activity.findViewById<android.view.View>(R.id.say).performClick() }
                    Thread.sleep(80)
                }
                levelSeen = false
                ui { Reader.play() }
                val limit = System.nanoTime() + 8_000_000_000L
                while (!levelSeen && System.nanoTime() < limit) Thread.sleep(40)
                assertTrue("Reader failed to resume audio on round ${round + 1}", levelSeen)
                assertTrue("Reader should be playing on round ${round + 1}", Reader.playing)
            }
            // Verify reading keeps advancing past the initial buffered lines after all 20 rounds.
            val beforeIdx = Reader.index
            val advLimit = System.nanoTime() + 15_000_000_000L
            while (Reader.index <= beforeIdx && System.nanoTime() < advLimit) Thread.sleep(100)
            assertTrue("Reader stalled at sentence $beforeIdx after 20 sample interrupts", Reader.index > beforeIdx)
        } finally {
            ui {
                Reader.unwatch(watcher)
                Reader.quiet()
                activity.finish()
            }
        }
    }
}
