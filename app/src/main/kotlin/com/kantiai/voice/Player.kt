package com.kantiai.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.kantiai.voice.text.Line
import com.kantiai.voice.text.Script
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Reads a script to the speaker. One thread makes the lines ahead of time, another one plays them, so the next sentence is
 * ready while the current one is heard. All calls and all callbacks are on the main thread.
 */
class Player(private val listener: Listener) {
    interface Listener {
        /** This sentence is heard now. */
        fun onSentence(index: Int)
        /** Loudness now, 0 to 1, about 30 times in a second. */
        fun onLevel(level: Float) {}
        fun onEnd()
        fun onError(problem: Exception)
    }

    @Volatile internal var levelsEnabled = true
    @Volatile var speed = 1f
    private val main = Handler(Looper.getMainLooper())
    private var run: Run? = null
    val active get() = run != null
    var paused = false; private set

    fun play(script: Script, from: Int) {
        stop()
        paused = false
        run = Run(script, from).also { it.start() }
    }

    internal fun playBook(book: Book, first: Section, from: Int, change: (Section) -> Unit) {
        stop()
        paused = false
        run = Run(first.script, from, book, first, change).also { it.start() }
    }

    internal val underruns get() = run?.underruns() ?: 0
    fun pause() { if (run != null && !paused) { paused = true; run?.speaker { setVolume(0f); pause() }; listener.onLevel(0f) } }
    fun resume() { if (run != null && paused) { paused = false; run?.speaker { setVolume(1f); play() } } }

    /** Silent at once: what is already in the speaker buffer is thrown away. */
    fun stop() {
        val r = run ?: return
        run = null
        r.stop()
        listener.onLevel(0f)
    }

    private class Sound(val line: Line, val pcm: ShortArray, val section: Section?)

    private inner class Run(
        val script: Script, val from: Int, val book: Book? = null, val first: Section? = null,
        val change: ((Section) -> Unit)? = null
    ) {
        val ticket = Engine.ticket()
        val queue = ArrayBlockingQueue<Any>(AHEAD)
        @Volatile var gone = false
        val track: AudioTrack = AudioTrack.Builder()
            .setAudioAttributes(SPEECH)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(Engine.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(BUFFER * 2, AudioTrack.getMinBufferSize(Engine.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
            .build()

        @Synchronized fun underruns() = if (open) track.underrunCount else 0

        fun start() {
            speaker { play() }
            thread(name = "kanti-make") { guard { make() } }
            thread(name = "kanti-play") { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO); guard { play() } }
        }

        fun stop() {
            gone = true
            Engine.stop(ticket)
            speaker { setVolume(0f); pause(); flush() }      // wakes the thread that waits in write()
        }

        private var open = true
        /** The thread that plays closes the speaker, the main thread controls it. Never both at once, and nothing after the close. */
        @Synchronized fun speaker(work: AudioTrack.() -> Unit) { if (open) track.work() }
        @Synchronized private fun head(): Long? = if (open) track.playbackHeadPosition.toLong() and 0xFFFFFFFFL else null
        @Synchronized private fun close() { open = false; track.release() }

        private fun guard(work: () -> Unit) {
            try { work() } catch (e: Exception) {
                if (!gone) main.post { if (run === this) { this@Player.stop(); listener.onError(e) } }
            }
        }

        private fun put(x: Any) { while (!gone && !queue.offer(x, 200, TimeUnit.MILLISECONDS)) {} }

        private fun make() {
            var quick = true
            var section = first
            var start = from
            while (!gone) {
                val chunk = section?.script ?: script
                for (i in start until chunk.sentences.size) Engine.sentence {
                    if (gone) return
                    for (line in chunk.lines(i, if (quick) Engine.firstLine() else Script.LONG)) {
                        if (gone) return
                        put(Sound(line, Engine.say(line.say, ticket) ?: return, section))
                        quick = false
                    }
                }
                val at = section?.at ?: break
                // Feed the same track through the boundary. Do not change the
                // screen or checkpoint until the first sample actually plays.
                section = try {
                    book?.find(at.copy(block = at.block + 1)) { gone } ?: break
                } catch (problem: Throwable) {
                    put(problem as? BookError ?: BookError(Reason.DAMAGED))
                    return
                }
                start = 0
            }
            put(END)
        }

        private fun play() {
            var heard = -1
            var current: Section? = null
            var written = 0L
            val tempo = Tempo()
            // The speaker is behind by what waits in the buffer. Tell the screen when a sample is heard, not when it is written.
            fun late() = ((written - (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL)) * 1000 / Engine.RATE).coerceIn(0, 2000)
            fun write(pcm: ShortArray) {
                var at = 0
                while (at < pcm.size && !gone) {
                    val n = track.write(pcm, at, pcm.size - at, AudioTrack.WRITE_BLOCKING)
                    check(n >= 0) { "The speaker returned $n" }
                    at += n; written += n
                    if (n == 0) Thread.sleep(10)                 // paused with a full buffer
                }
            }
            try {
                while (!gone) {
                    val next = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    if (next === END) break
                    if (next is BookError) throw next
                    val sound = next as Sound
                    if (sound.line.sentence != heard || current !== sound.section) {
                        current = sound.section
                        heard = sound.line.sentence
                        val i = heard
                        val section = current
                        val starts = written
                        main.postDelayed(object : Runnable {
                            override fun run() {
                                if (this@Run !== this@Player.run) return
                                val head = head() ?: return
                                if (paused || (head < starts && !gone)) {
                                    main.postDelayed(this, if (paused) 100L else 16L)
                                    return
                                }
                                if (section != null) change?.invoke(section)
                                listener.onSentence(i)
                            }
                        }, late())
                    }
                    val quiet = ShortArray(sound.line.pause * Engine.RATE / 1000)
                    for (part in arrayOf(sound.pcm, quiet)) {
                        var at = 0
                        while (at < part.size && !gone) {
                            val n = minOf(BLOCK, part.size - at)
                            tempo.set(speed)
                            write(tempo.put(part, at, n, false))
                            if (levelsEnabled) {
                                val level = level(part, at, n)
                                main.postDelayed({ if (run === this && !paused) listener.onLevel(level) }, late())
                            }
                            at += n
                        }
                    }
                }
                if (!gone) {
                    write(tempo.put(ShortArray(0), 0, 0, true))
                    write(ShortArray(Engine.RATE / 20))
                    while (!gone && late() > 0) Thread.sleep(20)
                    main.post { if (run === this) { run = null; listener.onLevel(0f); listener.onEnd() } }
                }
            } finally {
                tempo.close()
                gone = true
                Engine.stop(ticket)
                close()
            }
        }
    }

    companion object {
        private val END = Any()
        private const val AHEAD = 2                          // plus the line being synthesized
        private const val BUFFER = Engine.RATE / 2           // half a second: enough for a busy phone, and a change of speed is still heard soon
        private const val BLOCK = Engine.RATE / 30
        val SPEECH: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        private fun level(pcm: ShortArray, at: Int, n: Int): Float {
            var sum = 0.0
            for (i in at until at + n) sum += pcm[i].toDouble() * pcm[i]
            return (sqrt(sum / n) / 6500).toFloat().coerceIn(0f, 1f)
        }
    }
}
