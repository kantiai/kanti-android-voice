package com.kantiai.voice

import android.content.Context
import android.os.FileObserver
import android.os.Process
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

internal object VoiceUpdates {
    private const val TAG = "KantiVoice"
    private val worker = Executors.newSingleThreadExecutor { work ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "voice-update")
    }
    private var store: VoiceStore? = null
    private var watcher: FileObserver? = null

    fun start(context: Context, network: Boolean = true) = schedule(context.applicationContext, network)

    private fun schedule(app: Context, network: Boolean) {
        worker.execute {
            try {
                val voices = store ?: create(app).also { store = it }
                voices.run(System.currentTimeMillis(), network)
            } catch (e: Exception) {
                Log.w(TAG, "Voice update: ${e.javaClass.simpleName} ${e.message}")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun create(app: Context): VoiceStore {
        val key = app.assets.open("voice.der").use { it.readBytes() }
        val dir = File(app.createDeviceProtectedStorageContext().filesDir, "voices-v1")
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "voice directory unavailable" }
        val base = app.getString(R.string.voice_base)
        watcher = object : FileObserver(dir.absolutePath, MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == "state") schedule(app, false)
            }
        }.also { it.startWatching() }
        return VoiceStore(dir, key, { name, limit, target -> get(URL(base + name), limit, target) },
            Engine::stage, Engine::activate) { Log.i(TAG, it) }
    }

    private fun get(url: URL, limit: Int, file: File) {
        check(CookieHandler.getDefault() == null) { "cookie handler enabled" }
        val c = url.openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "KantiVoice")
            c.setRequestProperty("Accept-Encoding", "identity")
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            val length = c.contentLengthLong
            require(length <= limit) { "response too large" }
            c.inputStream.use { input ->
                FileOutputStream(file).use { output ->
                    val buffer = ByteArray(8192)
                    var count = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n
                        require(count <= limit) { "response too large" }
                        output.write(buffer, 0, n)
                    }
                    require(length < 0 || count.toLong() == length) { "truncated response" }
                    output.fd.sync()
                }
            }
        } finally {
            c.disconnect()
        }
    }
}
