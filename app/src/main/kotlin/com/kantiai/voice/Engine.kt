package com.kantiai.voice

import com.kantiai.voice.text.Script
import java.util.concurrent.atomic.AtomicLong

/** One sentence is made at a time in a process; callers wait for their turn. */
object Engine {
    const val SYSTEM_NAME = "en-us-kanti-tiny"
    const val RATE = 24000
    private val jobs = AtomicLong()
    @Volatile private var ready = false
    /** Seconds of speech made in one second of work, 0 while unknown. Measured on this phone. */
    @Volatile private var pace = 0f

    @Synchronized fun open() {
        if (ready) return
        System.loadLibrary("kanti")
        load()
        ready = true
    }

    // The update worker uses the idle instance. Readers never wait for an
    // update, including a trial or another process doing network I/O.
    private val gate = Object()
    private var readers = 0
    private var second = false
    @Volatile internal var versionChanged: (() -> Unit)? = null
    @Volatile var version = BUILTIN
        private set

    internal inline fun <T> sentence(block: () -> T): T {
        begin()
        try { return block() } finally { end() }
    }

    internal fun begin() = synchronized(gate) { readers++ }
    internal fun end() = synchronized(gate) {
        if (--readers == 0) gate.notifyAll()
    }

    // Only the single update worker calls these two methods.
    internal fun stage(file: ByteArray?, expected: String? = null) {
        open()
        check(prepare(file, !second)) { "native loader rejected voice" }
        if (expected != null) {
            val pcm = trial(!second) ?: error("native trial failed")
            check(sha256(pcm) == expected) { "trial sample mismatch" }
        }
    }

    internal fun activate(number: Int) {
        synchronized(gate) {
            while (readers > 0) gate.wait()
            second = !second
            version = number
            pace = 0f
        }
        versionChanged?.invoke()
    }

    /** A number for one sentence or a group of sentences. A later number is not touched when an earlier one is stopped. */
    fun ticket(): Long = jobs.incrementAndGet()

    /** Samples exactly as the engine makes them, or null when [ticket] was stopped. */
    fun raw(words: String, ticket: Long): ShortArray? {
        val began = System.nanoTime()
        val pcm = sentence { make(words.toByteArray(), ticket, second) } ?: return null
        if (pcm.size > RATE / 2) {
            val now = pcm.size.toFloat() / RATE / ((System.nanoTime() - began) / 1e9f)
            pace = if (pace == 0f) now else pace * 0.7f + now * 0.3f
        }
        return pcm
    }

    /** Samples without the silence of the engine at both ends, so that the pause between sentences is ours to choose. */
    fun say(words: String, ticket: Long): ShortArray? = raw(words, ticket)?.let(::trim)

    /** Ends the sentence with this ticket and all before it, within a few thousandths of a second. */
    fun stop(ticket: Long) { if (ready) halt(ticket) }

    /** Letters in the first line, so that a slow phone speaks after about half a second. */
    fun firstLine(): Int = pace.let { if (it == 0f) 90 else (it * 0.5f * 14).toInt().coerceIn(48, Script.LONG) }

    /**
     * Cuts the silence at both ends. Tiny often puts a short noise at the very edge of a line, with a clear silence between it
     * and the words. That noise goes too. The last sound of a word is safe: it is much closer to the word.
     */
    internal fun trim(pcm: ShortArray): ShortArray {
        val step = RATE / 200                                  // 5 ms
        val loud = BooleanArray((pcm.size + step - 1) / step) { w ->
            val at = w * step; val end = minOf(at + step, pcm.size)
            var sum = 0L
            for (i in at until end) sum += pcm[i].toLong() * pcm[i]
            sum > 45L * 45 * (end - at)
        }
        /** The first window of the words, counted from one end. A noise is at most [most] windows long, with [still] quiet ones behind it. */
        fun words(most: Int, still: Int, at: (Int) -> Boolean): Int {
            var i = 0; while (i < loud.size && !at(i)) i++
            if (i > 3) return i                                // not at the edge
            var end = i; while (end < loud.size && at(end)) end++
            var next = end; while (next < loud.size && !at(next)) next++
            return if (next < loud.size && end - i <= most && next - end >= still) next else i
        }
        val first = words(3, 12) { loud[it] }
        if (first >= loud.size) return ShortArray(0)
        val last = loud.lastIndex - words(12, 20) { loud[loud.lastIndex - it] }
        val a = maxOf(0, (first - 2) * step); val b = minOf(pcm.size, (last + 4) * step)
        val out = pcm.copyOfRange(a, b)
        for (i in 0 until minOf(step, out.size)) {             // no click at the edges
            out[i] = (out[i] * i / step).toShort()
            out[out.lastIndex - i] = (out[out.lastIndex - i] * i / step).toShort()
        }
        return out
    }

    // Not "internal": Kotlin gives internal functions another name and the C side would not be found.
    @JvmStatic private external fun load()
    @JvmStatic private external fun make(text: ByteArray, job: Long, second: Boolean): ShortArray?
    @JvmStatic private external fun prepare(file: ByteArray?, second: Boolean): Boolean
    @JvmStatic private external fun trial(second: Boolean): ByteArray?
    @JvmStatic private external fun halt(job: Long)
    @JvmStatic external fun sonicOpen(rate: Int): Long
    @JvmStatic external fun sonicClose(stream: Long)
    @JvmStatic external fun sonicSet(stream: Long, speed: Float, pitch: Float)
    @JvmStatic external fun sonicPut(stream: Long, pcm: ShortArray, at: Int, n: Int, last: Boolean): ShortArray?
}

/** Changes speed and pitch of samples on their way to the speaker. */
class Tempo : AutoCloseable {
    private val stream = Engine.sonicOpen(Engine.RATE)
    private var speed = 1f; private var pitch = 1f; private var used = false

    fun set(speed: Float, pitch: Float = 1f) {
        if (speed == this.speed && pitch == this.pitch) return
        this.speed = speed; this.pitch = pitch
        Engine.sonicSet(stream, speed, pitch); used = true
    }
    fun put(pcm: ShortArray, at: Int, n: Int, last: Boolean): ShortArray {
        if (!used) return if (at == 0 && n == pcm.size) pcm else pcm.copyOfRange(at, at + n)
        return Engine.sonicPut(stream, pcm, at, n, last) ?: error("No memory for a change of speed")
    }
    override fun close() = Engine.sonicClose(stream)
}
