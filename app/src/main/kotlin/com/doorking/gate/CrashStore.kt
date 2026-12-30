package com.doorking.gate

import android.app.Activity
import android.graphics.Typeface
import android.os.Build
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.doorking.gate.core.telemetry.TelemetrySanitizer
import com.doorking.gate.core.ui.copySensitiveText
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Formats scrubbed stack traces via [TelemetrySanitizer] for the inline startup crash fallback UI.
 */
object CrashStore {
    fun scrub(raw: String): String = TelemetrySanitizer.scrubText(raw)

    fun format(threadName: String, throwable: Throwable): String {
        val sw = StringWriter()
        sw.append("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
        sw.append(
            "Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.joinToString()})\n"
        )
        sw.append("Thread: $threadName\n\n")
        throwable.printStackTrace(PrintWriter(sw))
        return scrub(sw.toString())
    }

    fun showInlineCrashView(activity: Activity, trace: String, onRetry: () -> Unit) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val topPad = (52 * activity.resources.displayMetrics.density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, topPad, pad, pad)
        }

        val title = TextView(activity).apply {
            text = activity.getString(R.string.crash_report_title)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }

        val statusView = TextView(activity).apply {
            text = activity.getString(R.string.crash_report_status)
            textSize = 13f
            setPadding(0, pad / 3, 0, pad / 3)
        }

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, pad / 4, 0, pad / 2)
        }

        val copyBtn = Button(activity).apply {
            text = activity.getString(R.string.crash_report_copy)
            setOnClickListener {
                copySensitiveText(activity, "Doorking Crash", trace)
                Toast.makeText(activity, "Crash report copied", Toast.LENGTH_SHORT).show()
            }
        }

        val retryBtn = Button(activity).apply {
            text = activity.getString(R.string.crash_report_retry)
            setOnClickListener { btn ->
                btn.isEnabled = false
                if (!activity.isFinishing && !activity.isDestroyed) {
                    onRetry()
                }
            }
        }

        buttonRow.addView(copyBtn)
        buttonRow.addView(retryBtn)

        val body = TextView(activity).apply {
            text = trace
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, pad / 2, 0, pad)
        }

        val scroll = ScrollView(activity).apply {
            addView(body)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        root.addView(title)
        root.addView(statusView)
        root.addView(buttonRow)
        root.addView(scroll)
        activity.setContentView(root)
    }
}
