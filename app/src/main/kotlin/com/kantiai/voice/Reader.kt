package com.kantiai.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.kantiai.voice.text.Break
import com.kantiai.voice.text.Script
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** What is being read, and where. One for the whole app: the screen, the lock screen and the notification all show this. */
object Reader : Player.Listener {
    sealed interface State {
        data object Empty : State
        data object Preparing : State
        data class Opening(val host: String) : State
        data class Failed(val message: String, val again: Boolean) : State
        data object Ready : State
    }
    interface Watcher {
        val wantsLevels get() = true
        fun onReader() {}
        fun onLevel(level: Float) {}
    }

    var state: State = State.Empty; private set
    var reading: Reading? = null; private set
    var script: Script? = null; private set
    var index = 0; private set
    var playing = false; private set
    var finished = false; private set
    private var speedNow = 1f
    val speed get() = speedNow

    private lateinit var library: BookFiles
    // The active player may be reading a share. Home still points at the last file.
    private var lastBook: BookFiles.Item? = null
    internal val continueTitle get() = lastBook?.name ?: reading?.title
    internal val bookInBackground get() = lastBook != null && book == null
    internal var book: Book? = null
        private set
    internal var section: Section? = null
        private set
    internal val underruns get() = player.underruns
    internal var fileRequest = false
        private set
    private var sleepAt = 0L
    private val sleep = object : Runnable {
        override fun run() {
            val remaining = sleepAt - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                sleepAt = 0
                pause()
            } else main.postDelayed(this, minOf(60000L, remaining))
            tell()
        }
    }
    val sleepMinutes get() = ((sleepAt - android.os.SystemClock.elapsedRealtime() + 59999) / 60000).toInt().coerceAtLeast(0)
    fun timer(minutes: Int) {
        main.removeCallbacks(sleep)
        sleepAt = if (minutes > 0) android.os.SystemClock.elapsedRealtime() + minutes * 60000L else 0
        if (minutes > 0) main.postDelayed(sleep, 60000L)
        tell()
    }

    private val main = Handler(Looper.getMainLooper())
    private val watchers = LinkedHashSet<Watcher>()
    private val player = Player(this)
    private var playerReady = false
    private lateinit var app: Context
    @Volatile private var asked = 0
    private val prepare = Executors.newSingleThreadExecutor { Thread(it, "kanti-split") }
    private val files = Executors.newSingleThreadExecutor { Thread(it, "kanti-save") }
    internal var input: Incoming? = null
        private set
    internal val request get() = asked

    fun watch(w: Watcher) {
        watchers += w
        player.levelsEnabled = watchers.any { it.wantsLevels }
        w.onReader()
    }
    fun unwatch(w: Watcher) {
        watchers -= w
        player.levelsEnabled = watchers.any { it.wantsLevels }
    }
    private fun tell() = watchers.toList().forEach { it.onReader() }

    /** Called by every screen first. Brings back the last text after the phone ended the app. */
    fun attach(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        Settings.rememberTiny(app)
        speedNow = Settings.speed(app); player.speed = speedNow
        library = BookFiles(app)
        prepare.execute {
            // A cold share can arrive before this worker starts. Always recover
            // the book reference, but never replace a newer playback request.
            val previous = runCatching { library.saved() }.getOrNull()
            if (previous != null) {
                main.post { lastBook = previous; tell() }
                if (asked == 0) loadBook(0, previous)
            } else restore()
        }
    }

    // ---- opening ----
    internal fun open(text: String, subject: String?, selection: Boolean) {
        val mine = begin()
        prepare.execute {
            if (mine != asked) return@execute
            val source = if (selection) Incoming.selected(text) else Incoming.shared(text, subject)
            read(source, mine)
        }
    }

    private var warmed = false
    internal fun preparePicker() {
        if (warmed) return
        warmed = true
        prepare.execute {
            runCatching { Pdf.warm(app) }.onFailure { Log.w("Kanti", "PDF warmup unavailable", it) }
        }
    }

    internal fun openFile(uri: Uri?, mime: String?) {
        val mine = begin(file = true)
        prepare.execute { loadBook(mine, null, uri, mime) }
    }

    internal fun continueReading() {
        val item = lastBook
        if (item != null && (book == null || state != State.Ready)) {
            val mine = begin(file = true)
            prepare.execute { loadBook(mine, item, autoplay = true) }
        } else play()
    }

    private fun loadBook(mine: Int, saved: BookFiles.Item?, uri: Uri? = null, mime: String? = null,
                         autoplay: Boolean = saved == null) {
        if (mine != asked) return
        try {
            val item = saved ?: library.copy(uri, mime) { mine != asked }
            val opened = library.open(item, saved != null) { mine != asked }
            main.post {
                if (mine != asked) {
                    prepare.execute { opened.book.close() }
                    return@post
                }
                replaceBook(opened.book)
                fileRequest = true
                display(opened.section)
                index = opened.sentence
                finished = opened.finished
                state = State.Ready
                val current = item.copy(name = opened.book.source.title)
                lastBook = current
                prepare.execute {
                    runCatching { library.keep(current) }.onFailure { Log.w("Kanti", "Book position unavailable", it) }
                }
                if (saved == null) {
                    files.execute {
                        // The private book now replaces the previously shared note.
                        for (file in listOf(textFile, placeFile)) {
                            if (file.exists() && !file.delete()) Log.w("Kanti", "Previous note cleanup failed")
                        }
                    }
                    savePlace()
                }
                if (autoplay) play() else tell()
            }
        } catch (e: Throwable) {
            Log.w("Kanti", "Book open failed: ${e.javaClass.simpleName}")
            runCatching { library.discardOthers(library.saved()) }
            main.post { if (mine == asked) bookFailure(e) }
        }
    }

    private fun bookFailure(problem: Throwable) {
        val reason = (problem as? BookError)?.reason
        fail(app.getString(when (reason) {
            Reason.EMPTY -> R.string.empty_book
            Reason.SCAN -> R.string.scan
            Reason.LOCKED -> R.string.protected_book
            Reason.LANGUAGE -> R.string.not_english
            Reason.LARGE -> R.string.large_book
            Reason.NO_TEXT -> R.string.nothing
            Reason.ACCESS -> R.string.book_access
            else -> if (problem is SecurityException || problem is java.io.FileNotFoundException) R.string.book_access else R.string.damaged_book
        }), false)
    }

    private fun replaceBook(next: Book?) {
        val old = book
        book = next
        section = null
        if (old != null) prepare.execute { runCatching { old.close() }.onFailure { Log.w("Kanti", "Book close failed", it) } }
    }

    internal fun location(): String {
        val source = book?.source ?: return ""
        val at = section?.at ?: return ""
        return when (source) {
            is Plain -> "Part ${at.block + 1}"
            is Epub -> {
                val current = source.chapter(at)
                if (source.start >= 0 && current < source.start) source.toc[current].title
                else {
                    val offset = maxOf(0, source.start)
                    "Chapter ${current - offset + 1} of ${source.toc.size - offset}"
                }
            }
            else -> "${source.kind} ${at.unit + 1} of ${source.count}"
        }
    }

    internal fun shortLocation(): String {
        val source = book?.source ?: return ""
        val at = section?.at ?: return ""
        return when (source) {
            is Epub -> {
                val number = source.chapter(at) - maxOf(0, source.start) + 1
                if (number > 0) "Chapter $number" else app.getString(R.string.chapters)
            }
            is Pdf -> "Page ${at.unit + 1}"
            else -> location()
        }
    }

    private fun display(s: Section) {
        if (section === s) return
        section = s
        script = s.script
        reading = Reading(book!!.source.title, location(), s.script.text)
    }

    private fun begin(file: Boolean = false): Int {
        val mine = ++asked
        input = null
        fileRequest = file
        timer(0)
        state = State.Preparing
        quiet()
        return mine
    }

    private fun read(source: Incoming, mine: Int) {
        if (mine != asked) return
        val link = source.page
        if (link == null) {
            val text = source.text
            val title = source.subject?.takeIf { it.isNotEmpty() } ?: text.take(61).lineSequence().first().let {
                if (it.length > 60) it.take(60).substringBeforeLast(' ') + "\u2026" else it
            }
            val label = if (source.selection) R.string.selected_text else R.string.shared_text
            ready(Reading(title, app.getString(label), text), source, mine)
            return
        }
        main.post {
            if (mine != asked) return@post
            input = source
            state = State.Opening(java.net.URL(link).host.removePrefix("www.").take(100))
            tell()
            load(link, source, mine)
        }
    }

    private fun load(link: String, source: Incoming, mine: Int) {
        thread(name = "kanti-page") {
            val result = runCatching { Page.load(link) }
            result.onSuccess { prepare.execute { ready(it, source, mine) } }.onFailure { e ->
                main.post {
                    if (mine != asked) return@post
                    when (e) {
                        is PageProblem -> fail(e.message!!, e.again)
                        else -> {
                            Log.w("Kanti", "The page did not open: ${e.javaClass.simpleName}")
                            fail(app.getString(R.string.no_connection), true)
                        }
                    }
                }
            }
        }
    }

    internal fun reopen(source: Incoming) {
        val mine = begin()
        prepare.execute { read(source, mine) }
    }

    /** Stop also invalidates work that has yet to reach the speaker. */
    fun cancel() {
        asked++
        if (state != State.Ready) {
            input = null
            state = if (reading == null) State.Empty else State.Ready
        }
        quiet()
    }

    private fun fail(message: String, again: Boolean) { state = State.Failed(message, again); tell() }

    private fun ready(r: Reading, source: Incoming, mine: Int) {
        if (mine != asked) return
        var letters = 0
        var latin = 0
        for (c in r.text) if (c.isLetter()) {
            letters++
            if (c.code < 0x250) latin++
        }
        if (mine != asked) return
        val s = Script(r.text)
        main.post {
            if (mine != asked) return@post
            input = source
            if (letters > 0 && latin * 2 < letters) return@post fail(app.getString(R.string.not_english), false)
            if (s.sentences.isEmpty()) return@post fail(app.getString(R.string.nothing), false)
            replaceBook(null)
            reading = r; script = s; index = 0; finished = false; state = State.Ready
            // Preserve the 1.0.2 text checkpoint until the first book is opened.
            if (lastBook == null) save(r)
            play()
        }
    }

    // ---- playing ----
    fun play() {
        val s = script ?: return
        if (playing || state == State.Preparing || state is State.Opening) return
        if (state != State.Ready) input = null
        if (finished && book != null) {
            val first = (book?.source as? Epub)?.start?.takeIf { it >= 0 }
            return seek(Position(0), true, chapter = first)
        }
        if (finished) { index = 0; finished = false }
        playing = true
        state = State.Ready                                  // a newer page may have failed to open: this one is still here
        try {
            val service = Intent(app, ReadingService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(service) else app.startService(service)
        } catch (e: IllegalStateException) {
            return onError(e)
        }
        if (player.paused && player.active) player.resume()
        else thread(name = "kanti-open") {
            val opened = runCatching { Engine.open() }
            main.post {
                if (!playing || script !== s) return@post
                opened.onFailure { onError(Exception(it)) }
                if (opened.isSuccess && !player.active) { playerReady = true; startSound(s) }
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

    private fun startSound(s: Script) {
        val b = book
        val first = section
        try {
            if (b != null && first != null) player.playBook(b, first, index, ::display)
            else player.play(s, index)
        } catch (e: Exception) { onError(e) }
    }

    fun jump(to: Int) {
        val s = script ?: return
        index = to.coerceIn(0, s.sentences.lastIndex); finished = false
        player.stop()
        if (playing && playerReady) startSound(s) else { playing = false; play() }
        savePlace(); tell()
    }
    fun next() {
        if (state != State.Ready) return
        if (index < (script?.sentences?.lastIndex ?: 0)) step(index + 1)
        else section?.at?.let { seek(it.copy(block = it.block + 1), playing) }
    }

    fun previous() {
        if (state != State.Ready) return
        val at = section?.at
        if (index > 0 || at == null) step(maxOf(0, index - 1))
        else seek(at.copy(block = at.block - 1), playing, true)
    }

    internal fun seek(to: Position, speak: Boolean = playing, backwards: Boolean = false, chapter: Int? = null) {
        val b = book ?: return
        val mine = ++asked
        state = State.Preparing
        quiet()
        prepare.execute {
            val result = runCatching {
                if (chapter != null) b.chapter(chapter) { mine != asked }
                else b.find(to, backwards) { mine != asked }
            }
            main.post {
                if (mine != asked || book !== b) return@post
                result.exceptionOrNull()?.let { return@post bookFailure(it) }
                state = State.Ready
                result.getOrNull()?.let {
                    display(it)
                    index = if (backwards) it.script.sentences.lastIndex else 0
                    finished = false
                    savePlace()
                }
                if (speak) play() else tell()
            }
        }
    }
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
        if (problem is BookError) {
            playing = false
            player.stop()
            return bookFailure(problem)
        }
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
        s.sentences.forEachIndexed { i, x ->
            // A whole email may be one paragraph. Only lay out a screenful at a time.
            if (x.after != Break.SENTENCE || x.end - s.sentences[from].start >= 800 || i == s.sentences.lastIndex) {
                out += from..i
                from = i + 1
            }
        }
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
        files.execute {
            val json = JSONObject().put("title", r.title).put("source", r.source).put("text", r.text).toString()
            write(textFile, json)
            write(placeFile, "0 false")
        }
    }
    private fun savePlace() {
        if (reading == null) return
        val b = book
        if (b != null) return library.mark(b.id, section!!.at, index, finished)
        if (lastBook != null) return
        val place = "$index $finished"
        files.execute { write(placeFile, place) }
    }

    private fun restore() {
        if (asked != 0 || !textFile.exists()) return
        try {
            val j = JSONObject(textFile.readText())
            val r = Reading(j.getString("title"), j.getString("source"), j.getString("text"))
            val s = Script(r.text)
            val place = if (placeFile.exists()) placeFile.readText().split(' ') else listOf("0", "false")
            if (s.sentences.isEmpty()) return
            val savedIndex = place[0].toInt().coerceIn(0, s.sentences.lastIndex)
            val done = place[1] == "true"
            val original = if (r.source == app.getString(R.string.shared_text)) Incoming.shared(r.text, r.title).words() else null
            main.post {
                if (asked != 0) return@post
                reading = r; script = s; index = savedIndex; finished = done
                input = original
                state = State.Ready
                tell()
            }
        } catch (e: Exception) {
            Log.e("Kanti", "The saved text is damaged and was removed", e)
            textFile.delete(); placeFile.delete()
        }
    }

    private const val LETTERS_A_SECOND = 19f       // measured on a story of 5,000 words
}
