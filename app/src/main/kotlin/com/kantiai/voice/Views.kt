package com.kantiai.voice

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The three green bars of the Kanti mark. While the voice speaks they become its sound: every new loudness starts in the
 * middle and moves outwards. When it is silent they come back together as the mark.
 */
class BarsView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.phosphor); strokeCap = Paint.Cap.ROUND }
    private val now = FloatArray(MANY)
    private val levels = FloatArray(MANY / 2 + 1)
    private var speaking = false
    private var last = 0L
    private var waiting = false
    private val still get() = if (Build.VERSION.SDK_INT >= 26) !ValueAnimator.areAnimatorsEnabled() else
        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    init { for (i in now.indices) now[i] = rest(i) }

    private fun rest(i: Int) = when (i - MANY / 2) { -1 -> 0.5f; 0 -> 1f; 1 -> 0.64f; else -> 0f }

    fun level(v: Float) {
        waiting = false
        if (v > 0f) {
            speaking = true
            if (!still) for (i in levels.lastIndex downTo 1) levels[i] = levels[i - 1] * 0.985f
            levels[0] = v
        } else { speaking = false; levels.fill(0f) }
        invalidate()
    }
    /** A slow wave while a page is on its way. */
    fun waiting(on: Boolean) { if (waiting != on) { waiting = on; invalidate() } }

    private fun target(i: Int, t: Long): Float {
        val far = abs(i - MANY / 2)
        if (waiting && !still) return if (far <= 2) 0.35f + 0.35f * kotlin.math.sin(t / 260.0 + i * 0.9).toFloat() else 0f
        if (!speaking) return rest(i)
        if (still) return if (far <= 1) max(0.12f, levels[0] * floatArrayOf(1f, 0.7f)[far]) else 0f
        val fade = 1f - far.toFloat() / (MANY / 2 + 1)
        return max(0.05f, levels[far] * (0.35f + 0.65f * fade))
    }

    override fun onDraw(canvas: Canvas) {
        val t = drawingTime
        val dt = (t - last).coerceIn(0, 50); last = t
        val gap = minOf(width / (MANY + 1f), height * 0.24f)
        paint.strokeWidth = gap * 0.6f
        val tall = (height - paint.strokeWidth) / 2
        var moving = waiting && !still
        for (i in now.indices) {
            val to = target(i, t)
            val pull = 1f - Math.exp(-dt / (if (to > now[i]) 35.0 else 90.0)).toFloat()
            now[i] += (to - now[i]) * pull
            if (abs(to - now[i]) > 0.004f) moving = true else now[i] = to
            if (now[i] < 0.01f) continue
            val x = width / 2f + (i - MANY / 2) * gap
            val h = tall * now[i]
            paint.alpha = (255 * (now[i] * 12).coerceIn(0f, 1f)).toInt()
            canvas.drawLine(x, height / 2f - h, x, height / 2f + h, paint)
        }
        // Active playback already delivers fresh levels 30 times a second.
        if (moving && (waiting || !speaking)) postInvalidateOnAnimation()
    }

    private companion object { const val MANY = 31 }
}

/** A column that never gets wider than a comfortable line on a tablet. */
class Column(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun onMeasure(w: Int, h: Int) {
        val most = (620 * resources.displayMetrics.density).toInt()
        val full = MeasureSpec.getSize(w)
        val side = max(0, (full - most) / 2)
        if (inner < 0) inner = paddingLeft
        setPadding(inner + side, paddingTop, inner + side, paddingBottom)
        super.onMeasure(w, h)
    }
    private var inner = -1
}

internal fun one(v: Float) = String.format(java.util.Locale.US, "%.1f", v)

/** The speed slider: 0.5 to 3 in steps of 0.1. */
internal fun Activity.speedSlider(bar: SeekBar, value: TextView) {
    fun show(v: Float) {
        value.text = getString(R.string.speed_value, one(v))
        if (Build.VERSION.SDK_INT >= 30) bar.stateDescription = getString(R.string.speed_said, one(v))
    }
    bar.max = 25
    bar.progress = ((Reader.speed - Settings.SLOWEST) * 10).roundToInt()
    show(Reader.speed)
    bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(b: SeekBar, p: Int, byPerson: Boolean) {
            val v = (5 + p) / 10f
            show(v)
            if (byPerson) { Reader.setSpeed(v); if (!b.isPressed) Reader.saveSpeed() }
        }
        override fun onStartTrackingTouch(b: SeekBar) {}
        override fun onStopTrackingTouch(b: SeekBar) = Reader.saveSpeed()
    })
}

/** Keeps the content clear of the status bar, the navigation bar, the camera hole and the keyboard. */
internal fun Activity.fit(root: View, bottom: View = root) {
    if (Build.VERSION.SDK_INT < 30) return
    window.setDecorFitsSystemWindows(false)
    val dark = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    window.insetsController?.setSystemBarsAppearance(if (resources.getBoolean(R.bool.day)) dark else 0, dark)
    val top = root.paddingTop; val under = bottom.paddingBottom
    root.setOnApplyWindowInsetsListener { _, all ->
        val i = all.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        root.setPadding(i.left, top + i.top, i.right, if (bottom === root) under + i.bottom else root.paddingBottom)
        if (bottom !== root) bottom.setPadding(bottom.paddingLeft, bottom.paddingTop, bottom.paddingRight, under + i.bottom)
        all
    }
}

internal fun Activity.bindVoiceOffer() {
    findViewById<Button>(R.id.voice_update).setOnClickListener { VoiceUpdates.install(this) }
    findViewById<Button>(R.id.voice_not_now).setOnClickListener { VoiceUpdates.defer(this) }
}

internal fun Activity.showVoiceOffer(status: VoiceStatus) {
    val offer = status.offer?.takeIf { !status.deferred }
    findViewById<View>(R.id.voice_offer).visibility = if (offer != null) View.VISIBLE else View.GONE
    if (offer == null) return
    val ver = voiceLabel(offer.version)
    val size = voiceSize(offer.bytes)
    findViewById<TextView>(R.id.voice_offer_text).text = getString(R.string.voice_ready, ver, size)
    findViewById<TextView>(R.id.voice_offer_error).apply {
        visibility = if (status.error) View.VISIBLE else View.GONE
        if (status.error) setText(R.string.voice_update_failed)
    }
    findViewById<Button>(R.id.voice_update).apply {
        isEnabled = !status.busy
        setText(if (status.busy) R.string.voice_updating else R.string.voice_update)
        contentDescription = if (status.busy) getString(R.string.voice_updating) else getString(R.string.voice_update_said, ver, size)
    }
    findViewById<Button>(R.id.voice_not_now).apply {
        isEnabled = !status.busy
        contentDescription = getString(R.string.voice_not_now_said)
    }
}
