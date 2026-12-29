package com.kantiai.voice

import android.content.Context
import java.io.File

object Settings {
    const val SLOWEST = 0.5f
    const val FASTEST = 3f

    private fun file(c: Context, name: String) = File(c.createDeviceProtectedStorageContext().filesDir, name)
    private fun read(f: File) = if (f.exists()) f.readText().trim() else ""
    private fun write(f: File, value: String) {
        // The reader and the system service may start in separate processes at once.
        val part = File.createTempFile(f.name, ".part", f.parentFile)
        part.writeText(value)
        if (!part.renameTo(f)) {
            part.delete()
            throw java.io.IOException("Could not save ${f.name}")
        }
    }

    // Keep the same device-protected ID for upgrades that offer more voices.
    @Synchronized fun rememberTiny(c: Context) {
        val voice = file(c, "voice")
        if (!voice.exists()) {
            try {
                write(voice, "tiny")
            } catch (e: java.io.IOException) {
                android.util.Log.w("Kanti", "Could not save the voice preference", e)
            }
        }
    }

    fun speed(c: Context): Float = read(file(c, "speed")).toFloatOrNull()?.coerceIn(SLOWEST, FASTEST) ?: 1f
    fun setSpeed(c: Context, v: Float) = write(file(c, "speed"), v.toString())
}
