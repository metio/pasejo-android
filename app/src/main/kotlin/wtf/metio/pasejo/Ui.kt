// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import android.view.View
import android.view.WindowManager

/**
 * Keeps secrets off screenshots, recents and screen sharing, and keeps
 * autofill services, pasejo's own included, away from pasejo's fields.
 */
fun Activity.secure() {
    window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
    window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    setRecentsScreenshotEnabled(false)
}

/** What to say about an error, without the internals of unexpected ones, which the log gets; see [errorText]. */
fun phraseOf(error: Throwable): Phrase {
    val (text, args) = errorText(error)
    if (text == R.string.error_unexpected) Log.w("pasejo", "unexpected error", error)
    return Phrase(text, args)
}

/** [phraseOf] an error as a message in the activity's language. */
fun Activity.describe(error: Throwable): String {
    val (text, args) = phraseOf(error)
    return getString(text, *args.map(::worded).toTypedArray())
}

/** `arg` with a [Phrase] worded, its own arguments first. */
private fun Activity.worded(arg: Any): Any =
    if (arg is Phrase) getString(arg.text, *arg.args.map { worded(it) }.toTypedArray()) else arg

/**
 * Runs the clear of the latest copy after its delay. A newer copy cancels
 * the older one's clear, so each copy stays for the whole delay.
 */
class ClearSchedule(private val post: (Runnable, Long) -> Unit, private val cancel: (Runnable) -> Unit) {
    private var pending: Runnable? = null

    fun copied(delayMillis: Long, clear: () -> Unit) {
        pending?.let(cancel)
        val next = Runnable {
            pending = null
            clear()
        }
        pending = next
        post(next, delayMillis)
    }
}

/**
 * Copies `value` as sensitive and clears it after `seconds`, unless
 * another app's copy replaced it. In the background the app cannot read the
 * clipboard, so it clears whatever is there.
 */
object Clipboard {
    private val main = Handler(Looper.getMainLooper())
    private val schedule = ClearSchedule(main::postDelayed, main::removeCallbacks)

    fun copy(activity: Activity, label: String, value: String, seconds: Int = ManagedConfig.DEFAULT_CLIPBOARD_SECONDS) {
        val manager = activity.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, value).apply {
            description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        manager.setPrimaryClip(clip)
        schedule.copied(seconds * 1000L) {
            runCatching {
                val current = manager.primaryClip
                if (current == null || current.description.label == label) manager.clearPrimaryClip()
            }
        }
    }
}
