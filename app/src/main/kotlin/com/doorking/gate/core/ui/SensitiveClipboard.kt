package com.doorking.gate.core.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/**
 * Copies sensitive text (API keys, entry codes, card numbers, approval codes, bridge credentials)
 * with [ClipDescription.EXTRA_IS_SENSITIVE] set so Android hides it from clipboard previews.
 */
fun copySensitiveText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    cm.setPrimaryClip(clip)
}
