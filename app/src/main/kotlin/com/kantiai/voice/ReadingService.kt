package com.kantiai.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/** Keeps the reading alive with the screen off, and puts it on the lock screen and on the buttons of headphones. */
class ReadingService : Service(), Reader.Watcher {
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focus: AudioFocusRequest
    private lateinit var awake: PowerManager.WakeLock
    private val main = Handler(Looper.getMainLooper())
    private var hasFocus = false
    private var goOn = false                                 // paused by a call or another app, not by the person
    private var shown = ""
    private val rest = Runnable { stopSelf() }
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // A focus gain after a call must not restart the book on the loudspeaker.
            goOn = false
            if (Reader.playing) Reader.pause() else onReader()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Reader.attach(this)
        audio = getSystemService(AudioManager::class.java)
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(Player.SPEECH).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(::onFocus, main).build()
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kanti:reading").apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        session = MediaSession(this, "Kanti").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = Reader.play()
                override fun onPause() = Reader.pause()
                override fun onStop() = Reader.quiet()
                override fun onSkipToNext() = Reader.next()
                override fun onSkipToPrevious() = Reader.previous()
            }, main)
            setSessionActivity(open())
            isActive = true
        }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show()
        when (intent?.action) { TOGGLE -> Reader.toggle(); NEXT -> Reader.next(); BACK -> Reader.previous() }
        Reader.watch(this)
        return START_NOT_STICKY
    }

    override fun onReader() {
        main.removeCallbacks(rest)
        if (Reader.playing) {
            goOn = false
            if (!hasFocus) {
                hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!hasFocus) return Reader.pause()        // a phone call is on
            }
            if (!awake.isHeld) awake.acquire(4 * 60 * 60 * 1000L)
        } else {
            if (awake.isHeld) awake.release()
            if (hasFocus && !goOn) { audio.abandonAudioFocusRequest(focus); hasFocus = false }
            // Finished or left paused: after ten minutes the notification goes away. The place in the text is kept.
            main.postDelayed(rest, if (Reader.finished || Reader.state != Reader.State.Ready) 1000 else 10 * 60 * 1000L)
        }
        val r = Reader.reading ?: return
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (Reader.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, Reader.speed).build())
        val key = "${System.identityHashCode(r)} ${Reader.playing}"
        if (key == shown) return
        shown = key
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, r.title).putString(MediaMetadata.METADATA_KEY_ARTIST, r.source)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, night()).build())
        show()
    }

    /** The controls of a media session need no permission for notifications, so nobody is asked for one. */
    private fun show() {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
    }

    private fun onFocus(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> { hasFocus = true; if (goOn) { goOn = false; Reader.play() } }
            AudioManager.AUDIOFOCUS_LOSS -> { goOn = false; hasFocus = false; Reader.pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (Reader.playing) { goOn = true; Reader.pause() }
        }
    }

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, ReadActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    private fun action(icon: Int, label: Int, name: String) = Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label),
        PendingIntent.getService(this, 0, Intent(this, ReadingService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)).build()

    /** Android lays the title and the buttons over this picture, so it is only the night blue of Kanti. */
    private fun night(): Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { it.eraseColor(getColor(R.color.mark_bg)) }
    private var art: Bitmap? = null
    private fun cover(): Bitmap = art ?: Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(getColor(R.color.mark_bg))
        getDrawable(R.drawable.mark)!!.apply { setBounds(0, 0, 320, 320) }.draw(c)
        art = b
    }

    private fun notification(): Notification {
        val r = Reader.reading
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification).setLargeIcon(cover()).setColor(getColor(R.color.accent))
            .setContentTitle(r?.title ?: getString(R.string.app_name)).setContentText(r?.source ?: "")
            .setContentIntent(open()).setOngoing(Reader.playing).setShowWhen(false).setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(R.drawable.ic_previous, R.string.previous, BACK))
            .addAction(if (Reader.playing) action(R.drawable.ic_pause, R.string.pause, TOGGLE) else action(R.drawable.ic_play, R.string.play, TOGGLE))
            .addAction(action(R.drawable.ic_next, R.string.next, NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) { if (!Reader.playing) stopSelf() }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        Reader.unwatch(this)
        Reader.quiet()
        unregisterReceiver(unplugged)
        if (hasFocus) audio.abandonAudioFocusRequest(focus)
        if (awake.isHeld) awake.release()
        session.release()
        super.onDestroy()
    }

    private companion object {
        const val ID = 1
        const val CHANNEL = "reading"
        const val TOGGLE = "com.kantiai.voice.TOGGLE"
        const val NEXT = "com.kantiai.voice.NEXT"
        const val BACK = "com.kantiai.voice.BACK"
    }
}
