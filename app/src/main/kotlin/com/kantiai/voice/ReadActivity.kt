package com.kantiai.voice

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import com.kantiai.voice.text.Break
import com.kantiai.voice.text.Script

/** The page as text, with the sentence that is heard marked, and the controls under the thumb. */
open class ReadActivity : Activity(), Reader.Watcher {
    private lateinit var list: ListView
    private lateinit var bars: BarsView
    private lateinit var waiting: BarsView
    private var paragraphs: List<IntRange> = emptyList()
    private var shown: Reading? = null
    private var displayedScript: Script? = null
    private var marked = -1
    private var touched = 0L                                    // when the person last moved the text

    private val selection get() = this is SelectionActivity
    private var request = -1
    private var chooser: AlertDialog? = null
    private val voiceWatcher: (VoiceStatus) -> Unit = ::showVoiceOffer

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Reader.attach(this)
        // The worker can prepare a long selection while Android inflates the controls.
        if (state == null) take(intent) else request = state.getInt("request", -1)
        setContentView(R.layout.read)
        val root = findViewById<View>(R.id.root)
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            fit(root)
        else fit(root, findViewById(R.id.panel))
        list = findViewById(R.id.text); bars = findViewById(R.id.bars); waiting = findViewById(R.id.waiting)
        if (resources.configuration.fontScale >= 1.5f && resources.configuration.screenHeightDp < 640) {
            // Leave room for more lines while keeping all playback controls.
            bars.visibility = View.GONE
        }
        list.adapter = pages
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView, s: Int) { if (s == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) touched = SystemClock.uptimeMillis() }
            override fun onScroll(v: AbsListView, a: Int, b: Int, c: Int) {}
        })
        findViewById<View>(R.id.back).setOnClickListener {
            if (!selection && isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
        findViewById<View>(R.id.stop).setOnClickListener { finish() }
        findViewById<View>(R.id.choice).setOnClickListener { choosePage() }
        findViewById<View>(R.id.play).setOnClickListener { touched = 0; Reader.toggle() }
        findViewById<View>(R.id.next).setOnClickListener { touched = 0; Reader.next() }
        findViewById<View>(R.id.previous).setOnClickListener { touched = 0; Reader.previous() }
        findViewById<View>(R.id.again).setOnClickListener {
            if (Reader.fileRequest) browse() else Reader.input?.let(Reader::reopen)
        }
        findViewById<View>(R.id.timer).setOnClickListener { timer() }
        findViewById<View>(R.id.location).setOnClickListener { navigate() }
        bindVoiceOffer()
        speedSlider(findViewById(R.id.speed), findViewById(R.id.speed_value))
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        picked(code, result, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A host can request single top even for a normal activity.
        Reader.unwatch(this)
        take(intent)
        if (!isFinishing) Reader.watch(this)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("request", request)
    }

    private fun take(i: Intent) {
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val action = if (selection) Intent.ACTION_PROCESS_TEXT else Intent.ACTION_SEND
        if (!selection && (i.action == Intent.ACTION_VIEW || i.action == Intent.ACTION_SEND)) {
            @Suppress("DEPRECATION")
            val uri = runCatching {
                if (i.action == Intent.ACTION_VIEW) i.data
                // A browser may put a preview image in ClipData alongside
                // EXTRA_TEXT. Only an explicit stream overrides a text share.
                else i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                    ?: if (i.type == "text/plain" && i.hasExtra(Intent.EXTRA_TEXT)) null
                    else i.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            }.getOrNull()
            if (uri != null || i.action == Intent.ACTION_VIEW ||
                (i.type in listOf("application/pdf", "application/epub+zip"))) {
                chooser?.dismiss()
                touched = 0
                Reader.openFile(uri, i.type)
                request = Reader.request
                return
            }
        }
        if (i.action != action) {
            if (selection) finish()
            return
        }
        chooser?.dismiss()
        val key = if (selection) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
        // Copy only plain characters. Never follow a content URI or return an edit.
        val text = plain(i, key)
        val subject = if (selection) null else plain(i, Intent.EXTRA_SUBJECT)
        touched = 0
        Reader.open(text.orEmpty(), subject, selection)
        request = Reader.request
    }

    private fun plain(i: Intent, key: String): String? = try {
        i.getCharSequenceExtra(key)?.toString()
    } catch (e: RuntimeException) {
        android.util.Log.w("Kanti", "Unreadable text: ${e.javaClass.simpleName}")
        null
    }

    private fun dialogBuilder() = AlertDialog.Builder(this, if (resources.getBoolean(R.bool.day))
        android.R.style.Theme_Material_Light_Dialog_Alert else android.R.style.Theme_Material_Dialog_Alert)

    private fun options(labels: List<String>) = android.widget.ArrayAdapter(this, R.layout.reading_option, labels)

    private fun timer() {
        val minutes = intArrayOf(0, 5, 10, 15, 30, 45, 60)
        val labels = minutes.map { if (it == 0) getString(R.string.timer_off) else resources.getQuantityString(R.plurals.minutes, it, it) }
        chooser = dialogBuilder().setTitle(R.string.timer)
            .setSingleChoiceItems(options(labels), minutes.indexOf(Reader.sleepMinutes)) { d, i ->
                d.dismiss()
                Reader.timer(minutes[i])
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun navigate() {
        val b = Reader.book ?: return
        val source = b.source
        val at = Reader.section?.at ?: return
        val unit = at.unit
        val dialog = dialogBuilder().setNegativeButton(android.R.string.cancel, null)
        if (source is Pdf) {
            val field = android.widget.EditText(dialog.context).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                hint = getString(R.string.page_range, source.count)
                setText(String.format(java.util.Locale.US, "%d", unit + 1))
                selectAll()
            }
            val inset = (24 * resources.displayMetrics.density).toInt()
            val view = android.widget.FrameLayout(this).apply { setPadding(inset, 0, inset, 0); addView(field) }
            val d = dialog.setTitle(R.string.pages).setView(view).setPositiveButton(R.string.go, null).show()
            chooser = d
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = field.text.toString().toIntOrNull() ?: 0
                if (n !in 1..source.count) field.error = field.hint
                else {
                    d.dismiss()
                    if (Reader.book === b) Reader.seek(Position(n - 1))
                }
            }
        } else if (source is Epub) {
            val labels = source.toc.map { it.title }
            chooser = dialog.setTitle(R.string.chapters).setSingleChoiceItems(options(labels), source.chapter(at)) { d, n ->
                d.dismiss()
                if (Reader.book === b) Reader.seek(Position(source.toc[n].unit), chapter = n)
            }.show()
        }
    }

    private fun choosePage() {
        val source = Reader.input ?: return
        when {
            source.page != null -> Reader.reopen(source.words())
            source.links.size == 1 -> Reader.reopen(source.choose(source.links.single()))
            source.links.isNotEmpty() -> {
                chooser = dialogBuilder()
                    .setTitle(R.string.open_link)
                    .setItems(source.links.toTypedArray()) { _, which ->
                        if (source === Reader.input) Reader.reopen(source.choose(source.links[which]))
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun finish() {
        super.finish()
        stopSelection()
    }

    private fun stopSelection() {
        if (selection && request >= 0 && request == Reader.request &&
            !(Reader.finished && Reader.state == Reader.State.Ready)) Reader.cancel()
    }

    override fun onDestroy() {
        chooser?.dismiss()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        VoiceUpdates.watch(voiceWatcher)
        VoiceUpdates.start(this, !Reader.fileRequest)
        Reader.watch(this)
    }
    override fun onStop() {
        VoiceUpdates.unwatch(voiceWatcher)
        Reader.unwatch(this)
        if (isFinishing) stopSelection()
        super.onStop()
    }

    override val wantsLevels get() = bars.visibility == View.VISIBLE
    override fun onLevel(level: Float) = bars.level(level)

    override fun onReader() {
        if (isFinishing) return
        if (selection && (request != Reader.request || (Reader.finished && Reader.state == Reader.State.Ready))) {
            finish()
            return
        }
        val state = Reader.state
        val ready = state == Reader.State.Ready
        val source = Reader.input
        findViewById<View>(R.id.stop).visibility = if (selection && (ready || state == Reader.State.Preparing)) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.choice).apply {
            visibility = if (source != null && source.links.isNotEmpty() && (source.page != null || ready)) View.VISIBLE else View.GONE
            put(this, getString(if (source?.page != null) R.string.read_text else R.string.open_link))
        }
        findViewById<View>(R.id.message).visibility = if (ready) View.GONE else View.VISIBLE
        list.visibility = if (ready) View.VISIBLE else View.GONE
        findViewById<View>(R.id.panel).visibility = if (ready) View.VISIBLE else View.GONE
        waiting.waiting(state is Reader.State.Opening || (state == Reader.State.Preparing && Reader.fileRequest))
        val message = findViewById<TextView>(R.id.message_text)
        val again = findViewById<TextView>(R.id.again)
        again.setText(if (Reader.fileRequest) R.string.open_book else R.string.again)
        val book = Reader.book
        val canSeek = ready && book != null && book.source !is Plain
        findViewById<View>(R.id.location).apply {
            isClickable = canSeek
            isFocusable = canSeek
            contentDescription = if (canSeek) getString(R.string.where, Reader.reading!!.title + ". " + Reader.location(), book!!.source.kind.lowercase()) else null
        }
        findViewById<android.widget.Button>(R.id.timer).apply {
            visibility = if (ready && book != null) View.VISIBLE else View.GONE
            val m = Reader.sleepMinutes
            put(this, if (m == 0) "" else " $m")
            contentDescription = if (m == 0) getString(R.string.timer) else getString(R.string.timer_on, resources.getQuantityString(R.plurals.minutes, m, m))
        }
        again.visibility = View.GONE
        val title = findViewById<TextView>(R.id.title); val about = findViewById<TextView>(R.id.about)
        about.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (canSeek) R.drawable.ic_expand else 0, 0)
        about.setTextColor(getColor(if (canSeek) R.color.accent else R.color.muted))
        title.visibility = if (ready || state == Reader.State.Empty) View.VISIBLE else View.GONE
        about.visibility = if (ready) View.VISIBLE else View.GONE
        waiting.visibility = if (state == Reader.State.Preparing || state is Reader.State.Opening) View.VISIBLE else View.GONE
        when (state) {
            Reader.State.Preparing -> { put(message, if (Reader.fileRequest) getString(R.string.opening_book) else ""); title.text = ""; about.text = "" }
            is Reader.State.Opening -> { put(message, getString(R.string.opening, state.host)); title.text = ""; about.text = "" }
            is Reader.State.Failed -> { put(message, state.message); title.text = ""; about.text = ""; again.visibility = if (state.again || Reader.fileRequest) View.VISIBLE else View.GONE }
            Reader.State.Empty -> { put(message, getString(R.string.page_body)); title.text = getString(R.string.page_title); about.text = "" }
            Reader.State.Ready -> {
                val r = Reader.reading!!
                if (r !== shown) {
                    shown = r
                    displayedScript = Reader.script
                    paragraphs = if (book != null && getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled)
                        displayedScript!!.sentences.indices.map { it..it } else Reader.paragraphs()
                    marked = -1
                    list.setSelection(0)
                }
                val config = resources.configuration
                val wide = config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val available = if (wide) config.screenWidthDp * .6f else config.screenWidthDp.toFloat()
                val compact = available / config.fontScale < 300
                // Keep the destination usable even when there is room for only one line.
                // The full title remains in Continue reading and the spoken button label.
                if (book != null && compact) title.visibility = View.GONE
                put(title, if (selection) getString(R.string.selection) else r.title)
                val time = when {
                    Reader.finished -> getString(R.string.finished)
                    compact || selection -> getString(R.string.short_left, Reader.minutesLeft())
                    else -> left()
                }
                put(about, when {
                    book != null && Reader.finished -> time
                    book != null && compact -> Reader.shortLocation()
                    book != null -> Reader.location()
                    selection || compact -> time
                    else -> r.source + " \u00B7 " + time
                })
                if (Reader.index != marked) { val first = marked < 0; marked = Reader.index; pages.notifyDataSetChanged(); follow(first) }
            }
        }
        findViewById<ImageButton>(R.id.play).apply {
            setImageResource(if (Reader.playing) R.drawable.ic_pause else R.drawable.ic_play)
            contentDescription = getString(if (Reader.playing) R.string.pause else R.string.play)
        }
    }
    private fun put(v: TextView, s: String) { if (v.text.toString() != s) v.text = s }

    /** Keeps the sentence in the upper part of the screen, unless the person is looking somewhere else. */
    private fun follow(first: Boolean) {
        if (!first && SystemClock.uptimeMillis() - touched < 6000) return
        val at = paragraphs.indexOfFirst { marked in it }
        if (at < 0) return
        val current = shown
        list.post {
            if (shown !== current || Reader.reading !== current) return@post
            val space = if (resources.configuration.fontScale >= 1.5f) 0 else list.height / 4
            val row = list.getChildAt(at - list.firstVisiblePosition) as? TextView
            val layout = row?.layout
            if (row == null || layout == null) {
                list.setSelectionFromTop(at, space)
                list.post {
                    if (shown === current && Reader.reading === current) place(at, space, false)
                }
            } else place(at, space, !first && android.os.Build.VERSION.SDK_INT >= 26 && ValueAnimator.areAnimatorsEnabled())
        }
    }
    private fun place(at: Int, space: Int, smooth: Boolean) {
        val row = list.getChildAt(at - list.firstVisiblePosition) as? TextView ?: return
        val layout = row.layout ?: return
        val s = Reader.script?.sentences ?: return
        if (at !in paragraphs.indices || marked !in paragraphs[at]) return
        val from = s[marked].start - s[paragraphs[at].first].start
        val line = layout.getLineTop(layout.getLineForOffset(from.coerceIn(0, layout.text.length)))
        val y = row.top + line
        if (smooth && y in list.height / 12..list.height * 6 / 10) return             // already easy to see
        if (smooth) list.smoothScrollBy(y - space, 350) else list.setSelectionFromTop(at, space - line)
    }

    private val pages = object : BaseAdapter() {
        override fun getCount() = paragraphs.size
        override fun getItem(i: Int) = paragraphs[i]
        override fun getItemId(i: Int) = i.toLong()

        @SuppressLint("ClickableViewAccessibility")             // the click itself works for TalkBack and keyboards too
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val row = old as TextView? ?: (layoutInflater.inflate(R.layout.paragraph, parent, false) as TextView)
            val script = displayedScript ?: return row
            val range = paragraphs[i]
            val from = script.sentences[range.first].start
            val text = SpannableString(script.text.substring(from, script.sentences[range.last].end).replace('\n', ' '))
            val head = script.sentences[range.last].after == Break.HEADING
            if (android.os.Build.VERSION.SDK_INT >= 26) row.typeface = resources.getFont(if (head) R.font.bricolage else R.font.plex)
            row.textSize = if (head) 23f else 19f
            if (resources.configuration.fontScale >= 1.5f) row.setLineSpacing(0f, 1.1f)
            if (marked in range) {
                val s = script.sentences[marked]
                text.setSpan(BackgroundColorSpan(getColor(R.color.heard)), s.start - from, s.end - from, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            row.text = text
            var spot = -1
            row.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) spot = row.getOffsetForPosition(e.x, e.y); false }
            row.setOnClickListener {
                if (script !== Reader.script) return@setOnClickListener
                val place = if (spot >= 0) from + spot else from
                spot = -1; touched = 0
                Reader.jump(range.lastOrNull { script.sentences[it].start <= place } ?: range.first)
            }
            row.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, getString(R.string.from_here)))
                    if (head && android.os.Build.VERSION.SDK_INT >= 28) info.isHeading = true
                }
            }
            return row
        }
    }
}

/** Android launches this for a result. The default RESULT_CANCELED preserves editable notes. */
class SelectionActivity : ReadActivity()
