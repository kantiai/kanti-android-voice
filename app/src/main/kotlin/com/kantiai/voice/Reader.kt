package com.kantiai.voice

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.kantiai.voice.text.Break
import com.kantiai.voice.text.Script
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** What is being read, and where. One for the whole app: the screen, the lock screen and the notification all show this. */
object Reader : Player.Listener {
    sealed interface State {
        data object Empty : State
        data class Opening(val host: String) : State
        data class Failed(val message: String, val again: Boolean) : State
        data object Ready : State
    }
    interface Watcher { fun onReader() {}; fun onLevel(level: Float) {} }

    var state: State = State.Empty; private set
    var reading: Reading? = null; private set
    var script: Script? = null; private set
    var index = 0; private set
    var playing = false; private set
    var finished = false; private set
    private var speedNow = 1f
    val speed get() = speedNow

    private val main = Handler(Looper.getMainLooper())
    private val watchers = LinkedHashSet<Watcher>()
    private val player = Player(this)
    private lateinit var app: Context
    private var asked = 0                                       // counts requests, so that a slow page never replaces a newer one
    private var shared = ""

    fun watch(w: Watcher) { watchers += w; w.onReader() }
    fun unwatch(w: Watcher) { watchers -= w }
    private fun tell() = watchers.toList().forEach { it.onReader() }

    /** Called by every screen first. Brings back the last text after the phone ended the app. */
    fun attach(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        Settings.rememberTiny(app)
        speedNow = Settings.speed(app); player.speed = speedNow
        restore()
    }

    // ---- opening ----
    fun open(text: String, subject: String?) {
        shared = text
        quiet()
        val mine = ++asked
        val link = Page.linkIn(text)
        if (link == null) {
            val title = subject?.trim()?.takeIf { it.isNotEmpty() } ?: text.trim().lineSequence().first().trim().let { if (it.length > 60) it.take(60).substringBeforeLast(' ') + "\u2026" else it }
            ready(Reading(title, app.getString(R.string.shared_text), text.trim()), mine)
            return
        }
        state = State.Opening(link.substringAfter("://").substringBefore('/').removePrefix("www."))
        tell()
        thread(name = "kanti-page") {
            val result = runCatching { Page.load(link) }
            main.post {
                if (mine != asked) return@post
                result.onSuccess { ready(it, mine) }.onFailure { e ->
                    when (e) {
                        is PageProblem -> fail(e.message!!, e.again)
                        is IOException -> { Log.w("Kanti", "The page did not open: ${e.javaClass.simpleName}"); fail(app.getString(R.string.no_connection), true) }
                        else -> { Log.e("Kanti", "The page could not be read", e); fail(app.getString(R.string.no_connection), true) }
                    }
                }
            }
        }
    }

    fun again() = open(shared, null)

    private fun fail(message: String, again: Boolean) { state = State.Failed(message, again); tell() }

    private fun ready(r: Reading, mine: Int) {
        val letters = r.text.count { it.isLetter() }
        val latin = r.text.count { it.isLetter() && it.code < 0x250 }
        if (letters > 0 && latin * 2 < letters) return fail(app.getString(R.string.not_english), false)
        thread(name = "kanti-split") {                       // a whole book takes a moment
            val s = Script(r.text)
            main.post {
                if (mine != asked) return@post
                if (s.sentences.isEmpty()) return@post fail(app.getString(R.string.nothing), false)
                reading = r; script = s; index = 0; finished = false; state = State.Ready
                save(r)
                play()
            }
        }
    }

    // ---- playing ----
    fun play() {
        val s = script ?: return
        if (playing) return
        if (finished) { index = 0; finished = false }
        playing = true
        state = State.Ready                                  // a newer page may have failed to open: this one is still here
        app.startForegroundService(Intent(app, ReadingService::class.java))
        if (player.paused && player.active) player.resume()
        else thread(name = "kanti-open") {
            val opened = runCatching { Engine.open() }
            main.post {
                opened.onFailure { onError(Exception(it)) }
                if (opened.isSuccess && playing && script === s && !player.active) player.play(s, index)
            }
        }
        tell()
    }

    fun pause() {
        if (!playing) return
        playing = false
        player.pause()
        savePlace(); tell()
    }

    fun toggle() = if (playing) pause() else play()

    fun jump(to: Int) {
        val s = script ?: return
        index = to.coerceIn(0, s.sentences.lastIndex); finished = false
        player.stop()
        if (playing) player.play(s, index) else play()
        savePlace(); tell()
    }
    fun next() { if (index < (script?.sentences?.lastIndex ?: 0)) step(index + 1) }
    fun previous() = step(maxOf(0, index - 1))
    /** Moves without starting to speak when it was paused. */
    private fun step(to: Int) {
        if (playing) return jump(to)
        player.stop(); index = to; finished = false; savePlace(); tell()
    }

    /** Silent, and nothing waits in the speaker. The place is kept. */
    fun quiet() { playing = false; player.stop(); savePlace(); tell() }

    fun setSpeed(v: Float) { speedNow = v; player.speed = v; tell() }
    fun saveSpeed() = Settings.setSpeed(app, speedNow)

    override fun onSentence(index: Int) { this.index = index; savePlace(); tell() }
    override fun onLevel(level: Float) = watchers.toList().forEach { it.onLevel(level) }
    override fun onEnd() { playing = false; finished = true; index = script!!.sentences.lastIndex; savePlace(); tell() }
    override fun onError(problem: Exception) {
        Log.e("Kanti", "Reading stopped", problem)
        playing = false; player.stop()
        fail(app.getString(R.string.no_sound), false)
    }

    /** Minutes to the end at the chosen speed, or 0 when it is over. */
    fun minutesLeft(): Int {
        val s = script ?: return 0
        if (finished) return 0
        val letters = s.text.length - s.sentences[index].start
        val breaks = s.sentences.size - index
        val seconds = letters / LETTERS_A_SECOND + breaks * 0.3f
        return maxOf(1, Math.round(seconds / speedNow / 60))
    }

    /** From 0 to 1. */
    fun progress(): Float { val s = script ?: return 0f; return if (finished) 1f else s.sentences[index].start / s.text.length.toFloat() }

    /** The sentences of each paragraph, for the screen. */
    fun paragraphs(): List<IntRange> {
        val s = script ?: return emptyList()
        val out = ArrayList<IntRange>(); var from = 0
        s.sentences.forEachIndexed { i, x -> if (x.after != Break.SENTENCE || i == s.sentences.lastIndex) { out += from..i; from = i + 1 } }
        return out
    }

    // ---- the last text, kept on this phone only ----
    private val textFile get() = File(app.filesDir, "reading.json")
    private val placeFile get() = File(app.filesDir, "place")
    /** A full phone can keep nothing. Reading goes on, only the place is lost. */
    private fun write(f: File, value: String) {
        val part = File(f.path + ".part")
        try { part.writeText(value); if (!part.renameTo(f)) throw IOException("rename") } catch (e: IOException) { Log.e("Kanti", "Could not keep ${f.name}", e); part.delete() }
    }

    private fun save(r: Reading) {
        savePlace()
        val json = JSONObject().put("title", r.title).put("source", r.source).put("text", r.text).toString()
        write(textFile, json)
    }
    private fun savePlace() { if (reading != null) write(placeFile, "$index $finished") }

    private fun restore() {
        if (!textFile.exists()) return
        try {
            val j = JSONObject(textFile.readText())
            val r = Reading(j.getString("title"), j.getString("source"), j.getString("text"))
            val s = Script(r.text)
            val place = if (placeFile.exists()) placeFile.readText().split(' ') else listOf("0", "false")
            if (s.sentences.isEmpty()) return
            reading = r; script = s; index = place[0].toInt().coerceIn(0, s.sentences.lastIndex); finished = place[1] == "true"
            state = State.Ready
        } catch (e: Exception) {
            Log.e("Kanti", "The saved text is damaged and was removed", e)
            textFile.delete(); placeFile.delete()
        }
    }

    private const val LETTERS_A_SECOND = 19f       // measured on a story of 5,000 words
}
