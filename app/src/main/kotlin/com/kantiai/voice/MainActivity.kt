package com.kantiai.voice

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings.Secure
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import com.kantiai.voice.text.Script
import kotlin.concurrent.thread

/** Hear it, make it the voice of the phone, and learn how to have a page read. */
class MainActivity : Activity(), Player.Listener, Reader.Watcher {
    private val player = Player(this)
    private val main = Handler(Looper.getMainLooper())
    private var asked = 0
    private lateinit var bars: BarsView
    private lateinit var words: EditText
    private lateinit var say: ImageButton
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val focus by lazy {
        Focus(audio, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, ::onFocus)
    }
    private val chosen = object : ContentObserver(main) { override fun onChange(self: Boolean) = showSystem() }
    private val voiceWatcher: (VoiceStatus) -> Unit = ::showVoice

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Reader.attach(this)
        setContentView(R.layout.main)
        fit(findViewById(R.id.root))
        bars = findViewById(R.id.bars); words = findViewById(R.id.words); say = findViewById(R.id.say)
        say.setOnClickListener { if (player.active || waiting) hush() else speak() }

        speedSlider(findViewById(R.id.speed), findViewById(R.id.speed_value))

        findViewById<Button>(R.id.open_book).setOnClickListener { hush(); browse() }
        findViewById<Button>(R.id.system_open).setOnClickListener {
            try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } catch (e: ActivityNotFoundException) {
                try { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: ActivityNotFoundException) { Log.w("Kanti", "No voice settings", e) }
                Toast.makeText(this, R.string.system_lost, Toast.LENGTH_LONG).show()
            }
        }
        findViewById<Button>(R.id.voice_update).setOnClickListener { VoiceUpdates.install(this) }
        findViewById<Button>(R.id.voice_not_now).setOnClickListener { VoiceUpdates.defer(this) }
        findViewById<Button>(R.id.voice_manage_update).setOnClickListener { VoiceUpdates.install(this) }
        findViewById<Button>(R.id.voice_rollback).setOnClickListener { VoiceUpdates.rollback(this) }
        findViewById<View>(R.id.go_on).setOnClickListener { hush(); startActivity(Intent(this, ReadActivity::class.java)); Reader.continueReading() }
        findViewById<View>(R.id.licences).setOnClickListener { startActivity(Intent(this, LicencesActivity::class.java)) }
        thread(name = "kanti-open") { runCatching { Engine.open() }.onFailure { Log.e("Kanti", "The voice did not load", it) } }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        picked(code, result, data)
    }

    override fun onStart() {
        super.onStart()
        VoiceUpdates.watch(voiceWatcher)
        VoiceUpdates.start(this)
        contentResolver.registerContentObserver(Secure.getUriFor(Secure.TTS_DEFAULT_SYNTH), false, chosen)
        showSystem()
        Reader.watch(this)
    }
    override fun onStop() {
        super.onStop()
        VoiceUpdates.unwatch(voiceWatcher)
        contentResolver.unregisterContentObserver(chosen)
        Reader.unwatch(this)
        if (!isChangingConfigurations) hush()
    }
    override fun onDestroy() { hush(); super.onDestroy() }

    // ---- type and hear ----
    private var waiting = false
    /** Another voice speaks for a moment. TalkBack does this right after a tap on the button: it says the new name of the button. */
    private var held = false
    private fun onFocus(change: Int) = when (change) {
        AudioManager.AUDIOFOCUS_GAIN, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT -> { held = false; player.resume() }
        AudioManager.AUDIOFOCUS_LOSS -> hush()
        else -> { held = true; player.pause() }
    }
    private fun speak() {
        val text = words.text.toString()
        val script = Script(text)
        if (script.sentences.isEmpty()) { words.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(words, 0); return }
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(words.windowToken, 0)
        Reader.pause()
        if (!focus.take()) return
        val mine = ++asked
        waiting = true; held = false; button()
        thread(name = "kanti-open") {
            val opened = runCatching { Engine.open() }
            main.post {
                if (mine != asked) return@post
                waiting = false
                opened.onSuccess { player.speed = Reader.speed; player.play(script, 0); if (held) player.pause() }.onFailure { onError(Exception(it)) }
                button()
            }
        }
    }
    private fun hush() { asked++; waiting = false; held = false; player.stop(); focus.drop(); button() }
    private fun button() {
        val on = player.active || waiting
        say.setImageResource(if (on) R.drawable.ic_stop else R.drawable.ic_play)
        say.contentDescription = getString(if (on) R.string.stop else R.string.say)
    }
    override fun onSentence(index: Int) {}
    override fun onLevel(level: Float) = bars.level(level)
    override fun onEnd() { focus.drop(); button() }
    override fun onError(problem: Exception) {
        Log.e("Kanti", "Could not speak", problem)
        Toast.makeText(this, R.string.no_sound, Toast.LENGTH_LONG).show(); button()
    }

    // ---- the voice of the phone ----
    private fun isPhoneVoice(): Boolean {
        val set = Secure.getString(contentResolver, Secure.TTS_DEFAULT_SYNTH)
        val engines = packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0).map { it.serviceInfo.packageName }
        return if (set != null && set in engines) set == packageName else engines.distinct() == listOf(packageName)
    }
    private fun showSystem() {
        val on = isPhoneVoice()
        findViewById<View>(R.id.system_check).visibility = if (on) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.system_title).setText(if (on) R.string.system_on else R.string.system_off)
        findViewById<TextView>(R.id.system_body).setText(if (on) R.string.system_on_body else R.string.system_off_body)
        findViewById<Button>(R.id.system_open).apply {
            setText(if (on) R.string.system_on_button else R.string.system_off_button)
            setBackgroundResource(R.drawable.button_quiet)
            setTextColor(getColor(R.color.accent))
        }
    }

    // ---- voice updates ----
    private fun showVoice(status: VoiceStatus) {
        val homeOffer = status.offer?.takeIf { !status.deferred }
        findViewById<View>(R.id.voice_offer).visibility = if (homeOffer != null) View.VISIBLE else View.GONE
        if (homeOffer != null) {
            val ver = voiceLabel(homeOffer.version)
            val size = voiceSize(homeOffer.bytes)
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

        val deferredOffer = status.offer?.takeIf { status.deferred }
        val prev = status.previousVersion
        val showManage = deferredOffer != null || prev != null
        findViewById<View>(R.id.voice_manage).visibility = if (showManage) View.VISIBLE else View.GONE
        if (showManage) {
            findViewById<TextView>(R.id.voice_manage_text).text = when {
                deferredOffer != null && prev != null ->
                    getString(R.string.voice_using_and_deferred, voiceLabel(status.activeVersion), voiceLabel(deferredOffer.version), voiceSize(deferredOffer.bytes))
                deferredOffer != null ->
                    getString(R.string.voice_deferred, voiceLabel(deferredOffer.version), voiceSize(deferredOffer.bytes))
                else ->
                    getString(R.string.voice_using, voiceLabel(status.activeVersion))
            }
            findViewById<TextView>(R.id.voice_manage_error).apply {
                when {
                    deferredOffer != null && status.error -> { visibility = View.VISIBLE; setText(R.string.voice_update_failed) }
                    status.rollbackError -> { visibility = View.VISIBLE; setText(R.string.voice_rollback_failed) }
                    else -> visibility = View.GONE
                }
            }
            findViewById<Button>(R.id.voice_manage_update).apply {
                visibility = if (deferredOffer != null) View.VISIBLE else View.GONE
                if (deferredOffer != null) {
                    val ver = voiceLabel(deferredOffer.version)
                    val size = voiceSize(deferredOffer.bytes)
                    isEnabled = !status.busy
                    setText(if (status.busy) R.string.voice_updating else R.string.voice_update)
                    contentDescription = if (status.busy) getString(R.string.voice_updating) else getString(R.string.voice_update_said, ver, size)
                }
            }
            findViewById<Button>(R.id.voice_rollback).apply {
                visibility = if (prev != null) View.VISIBLE else View.GONE
                if (prev != null) {
                    isEnabled = !status.busy
                    contentDescription = getString(R.string.voice_rollback_said, voiceLabel(prev))
                }
            }
        }
    }

    // ---- Continue reading ----
    override val wantsLevels = false
    override fun onReader() {
        player.speed = Reader.speed
        val title = Reader.continueTitle
        findViewById<View>(R.id.go_on).visibility = if (title == null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.go_on_title).text = title
        findViewById<TextView>(R.id.go_on_state).text = when {
            Reader.bookInBackground -> getString(R.string.go_on)
            Reader.playing -> getString(R.string.reading_now)
            Reader.finished -> getString(R.string.from_start)
            else -> getString(R.string.go_on) + " \u00B7 " + (if (Reader.book != null) Reader.location() else left())
        }
    }
}

internal fun Activity.left(): String {
    val m = Reader.minutesLeft()
    return getString(R.string.left, resources.getQuantityString(R.plurals.minutes, m, m))
}
