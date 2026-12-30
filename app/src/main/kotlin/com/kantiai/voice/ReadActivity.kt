package com.kantiai.voice

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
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

/** The page as text, with the sentence that is heard marked, and the controls under the thumb. */
class ReadActivity : Activity(), Reader.Watcher {
    private lateinit var list: ListView
    private lateinit var bars: BarsView
    private lateinit var waiting: BarsView
    private var paragraphs: List<IntRange> = emptyList()
    private var shown: Reading? = null
    private var marked = -1
    private var touched = 0L                                    // when the person last moved the text

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Reader.attach(this)
        setContentView(R.layout.read)
        fit(findViewById(R.id.root), findViewById(R.id.panel))
        list = findViewById(R.id.text); bars = findViewById(R.id.bars); waiting = findViewById(R.id.waiting)
        list.adapter = pages
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView, s: Int) { if (s == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) touched = SystemClock.uptimeMillis() }
            override fun onScroll(v: AbsListView, a: Int, b: Int, c: Int) {}
        })
        findViewById<View>(R.id.back).setOnClickListener { if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java)); finish() }
        findViewById<View>(R.id.play).setOnClickListener { touched = 0; Reader.toggle() }
        findViewById<View>(R.id.next).setOnClickListener { touched = 0; Reader.next() }
        findViewById<View>(R.id.previous).setOnClickListener { touched = 0; Reader.previous() }
        findViewById<View>(R.id.again).setOnClickListener { Reader.again() }
        speedSlider(findViewById(R.id.speed), findViewById(R.id.speed_value))
        if (state == null) take(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); take(intent) }

    private fun take(i: Intent) {
        if (i.action != Intent.ACTION_SEND || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        touched = 0
        Reader.open(text, i.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    override fun onStart() { super.onStart(); VoiceUpdates.start(this); Reader.watch(this) }
    override fun onStop() { super.onStop(); Reader.unwatch(this) }

    override fun onLevel(level: Float) = bars.level(level)

    override fun onReader() {
        val state = Reader.state
        val ready = state == Reader.State.Ready
        findViewById<View>(R.id.message).visibility = if (ready) View.GONE else View.VISIBLE
        list.visibility = if (ready) View.VISIBLE else View.GONE
        findViewById<View>(R.id.panel).visibility = if (ready) View.VISIBLE else View.GONE
        waiting.waiting(state is Reader.State.Opening)
        val message = findViewById<TextView>(R.id.message_text)
        val again = findViewById<View>(R.id.again)
        again.visibility = View.GONE
        val title = findViewById<TextView>(R.id.title); val about = findViewById<TextView>(R.id.about)
        when (state) {
            is Reader.State.Opening -> { put(message, getString(R.string.opening, state.host)); title.text = ""; about.text = "" }
            is Reader.State.Failed -> { put(message, state.message); title.text = ""; about.text = ""; again.visibility = if (state.again) View.VISIBLE else View.GONE }
            Reader.State.Empty -> { put(message, getString(R.string.page_body)); title.text = getString(R.string.page_title); about.text = "" }
            Reader.State.Ready -> {
                val r = Reader.reading!!
                if (r !== shown) { shown = r; paragraphs = Reader.paragraphs(); marked = -1; pages.notifyDataSetChanged() }
                put(title, r.title)
                put(about, r.source + " \u00B7 " + if (Reader.finished) getString(R.string.finished) else left())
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
        list.post {
            val space = list.height / 4
            val row = list.getChildAt(at - list.firstVisiblePosition) as? TextView
            val layout = row?.layout
            if (row == null || layout == null) {
                list.setSelectionFromTop(at, space)
                list.post { place(at, space, false) }
            } else place(at, space, !first && ValueAnimator.areAnimatorsEnabled())
        }
    }
    private fun place(at: Int, space: Int, smooth: Boolean) {
        val row = list.getChildAt(at - list.firstVisiblePosition) as? TextView ?: return
        val layout = row.layout ?: return
        val s = Reader.script?.sentences ?: return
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
            val script = Reader.script ?: return row
            val range = paragraphs[i]
            val from = script.sentences[range.first].start
            val text = SpannableString(script.text.substring(from, script.sentences[range.last].end).replace('\n', ' '))
            val head = script.sentences[range.last].after == Break.HEADING
            row.typeface = resources.getFont(if (head) R.font.bricolage else R.font.plex)
            row.textSize = if (head) 23f else 19f
            if (marked in range) {
                val s = script.sentences[marked]
                text.setSpan(BackgroundColorSpan(getColor(R.color.heard)), s.start - from, s.end - from, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            row.text = text
            var spot = -1
            row.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) spot = row.getOffsetForPosition(e.x, e.y); false }
            row.setOnClickListener {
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
