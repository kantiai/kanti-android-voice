package com.kantiai.voice

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast

internal const val PICK_BOOK = 47
internal fun Activity.browse() {
    val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "application/epub+zip", "text/plain", "text/html", "text/markdown", "text/x-markdown", "application/xhtml+xml"))
    try {
        startActivityForResult(pick, PICK_BOOK)
        Reader.preparePicker()
    }
    catch (e: ActivityNotFoundException) { Toast.makeText(this, R.string.pick_lost, Toast.LENGTH_LONG).show() }
}

internal fun Activity.picked(code: Int, result: Int, data: Intent?) {
    if (code != PICK_BOOK || result != Activity.RESULT_OK) return
    val uri = data?.data ?: return
    // Use the picker's existing grant. Copy and parse while Android brings up
    // the screen, without dispatching a second VIEW request for the same URI.
    Reader.openFile(uri, data.type)
    if (this !is ReadActivity) startActivity(Intent(this, ReadActivity::class.java))
}
