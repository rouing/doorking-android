package com.doorking.gate

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.concurrent.thread

/**
 * Local file-backed crash store that survives Android 14–16 Background Activity Launch restrictions
 * and scrubs sensitive tokens/URLs/PII from stack traces for local inspection and copy.
 */
object CrashStore {
    private const val FILE_NAME = "last_crash.txt"

    private val BEARER_RE = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
    private val DKS_TOKEN_RE = Regex("\\bdks_[A-Za-z0-9_-]{8,}\\b")
    private val URL_RE = Regex("https?://[^\\s\"'<>)]+")
    private val EMAIL_RE = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val FORMATTED_PHONE_RE = Regex("(?<!\\d)(?:\\+?1[-.\\s])?(?:\\(\\d{3}\\)|\\d{3})[-.\\s]\\d{3}[-.\\s]\\d{4}(?!\\d)")
    private val TEN_DIGIT_PHONE_RE = Regex("(?<![\\dA-Fa-f])\\d{10}(?![\\dA-Fa-f])")

    fun scrub(raw: String): String = raw
        .replace(BEARER_RE, "Bearer [REDACTED]")
        .replace(DKS_TOKEN_RE, "[REDACTED_TOKEN]")
        .replace(URL_RE, "[REDACTED_URL]")
        .replace(EMAIL_RE, "[REDACTED_EMAIL]")
        .replace(FORMATTED_PHONE_RE, "[REDACTED_PHONE]")
        .replace(TEN_DIGIT_PHONE_RE, "[REDACTED_PHONE]")

    fun format(threadName: String, throwable: Throwable): String {
        val sw = StringWriter()
        sw.append("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
        sw.append("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.joinToString()})\n")
        sw.append("Thread: $threadName\n\n")
        throwable.printStackTrace(PrintWriter(sw))
        return scrub(sw.toString())
    }

    fun record(context: Context, threadName: String, throwable: Throwable): String {
        val text = format(threadName, throwable)
        runCatching {
            File(context.filesDir, FILE_NAME).writeText(text)
        }
        return text
    }

    fun read(context: Context): String? = runCatching {
        val f = File(context.filesDir, FILE_NAME)
        if (f.exists()) f.readText().takeIf { it.isNotBlank() } else null
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }

    fun installHandler(app: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            record(app, thread.name, throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun showInlineCrashView(
        activity: Activity,
        trace: String,
        onRetry: () -> Unit,
    ) {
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
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Doorking Crash", trace))
                Toast.makeText(activity, "Crash report copied", Toast.LENGTH_SHORT).show()
            }
        }

        val retryBtn = Button(activity).apply {
            text = activity.getString(R.string.crash_report_retry)
            setOnClickListener { btn ->
                btn.isEnabled = false
                thread(name = "doorking-crash-clear", isDaemon = true) {
                    clear(activity)
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            onRetry()
                        }
                    }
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
                1f,
            )
        }

        root.addView(title)
        root.addView(statusView)
        root.addView(buttonRow)
        root.addView(scroll)
        activity.setContentView(root)
    }
}
