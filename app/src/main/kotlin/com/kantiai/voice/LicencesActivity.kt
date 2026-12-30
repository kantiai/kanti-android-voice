package com.kantiai.voice

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class LicencesActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.licences)
        fit(findViewById(R.id.root), findViewById(R.id.scroll))
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.source).setOnClickListener {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE))) } catch (e: ActivityNotFoundException) { Toast.makeText(this, SOURCE, Toast.LENGTH_LONG).show() }
        }
        val list = findViewById<LinearLayout>(R.id.list)
        for ((title, file) in PARTS) {
            list.addView(TextView(this, null, 0, R.style.Display).apply {
                text = title; textSize = 18f; setPadding(0, (28 * resources.displayMetrics.density).toInt(), 0, (6 * resources.displayMetrics.density).toInt())
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            })
            list.addView(TextView(this, null, 0, R.style.Body).apply {
                // The files are folded at 80 letters. Here every paragraph takes the width of the screen.
                text = assets.open("licences/$file.txt").bufferedReader().readText().trim().replace(Regex("(?<=[^\\n])\\n(?=[^\\s\\-*\\d])"), " ")
                textSize = 14f
            })
        }
    }

    override fun onResume() {
        super.onResume()
        Engine.versionChanged = { runOnUiThread { showVersion() } }
        showVersion()
    }

    override fun onPause() {
        Engine.versionChanged = null
        super.onPause()
    }

    private fun showVersion() {
        val app = packageManager.getPackageInfo(packageName, 0).versionName
        val v = Engine.version
        val label = "${v / 10000}.${v / 100 % 100}.${v % 100}"
        val note = if (v > BUILTIN) getString(R.string.voice_updated) else ""
        findViewById<TextView>(R.id.version).text = getString(R.string.version, app, label, note)
    }

    private companion object {
        const val SOURCE = "https://github.com/kantiai/kanti-android-voice"
        val PARTS = listOf("Kanti Voice" to "notice", "CMU Pronouncing Dictionary" to "cmudict", "Bricolage Grotesque" to "font-bricolage-grotesque",
            "IBM Plex Sans" to "font-ibm-plex-sans", "jsoup" to "jsoup", "PdfBox-Android" to "pdfbox", "Apache License 2.0, for Kanti Voice, Sonic and PdfBox-Android" to "apache-2.0")
    }
}
