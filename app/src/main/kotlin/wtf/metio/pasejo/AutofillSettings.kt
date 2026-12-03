// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.autofill.AutofillManager
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Reads the phone's autofill settings and opens the screens that change
 * them. Chrome's choice comes from the content provider every Chrome
 * channel exports from Chrome 135 on; it needs no permission, only the
 * channels' visibility, which the manifest's `<queries>` declares.
 */
object AutofillSettings {
    private const val PROVIDER = ".AutofillThirdPartyModeContentProvider"
    private const val PATH = "autofill_third_party_mode"
    private const val COLUMN = "autofill_third_party_state"

    // A query can start Chrome's process, so the channels are asked on a
    // thread of their own rather than the main thread or the core's worker.
    private val reader = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** The system's half of a reading, without Chrome; cheap enough for every render. */
    fun service(context: Context): AutofillReading {
        val autofill = context.getSystemService(AutofillManager::class.java)
            ?: return AutofillReading(supported = false, active = false, another = false)
        val supported = autofill.isAutofillSupported
        val active = supported && autofill.hasEnabledAutofillServices()
        return AutofillReading(
            supported = supported,
            active = active,
            another = supported && !active && autofill.autofillServiceComponentName != null,
        )
    }

    /** Reads [chrome] off the main thread and hands the answers to [done] on it. */
    fun readChrome(context: Context, done: (List<ChromeReading>) -> Unit) {
        reader.execute {
            val readings = chrome(context)
            main.post { done(readings) }
        }
    }

    /** What every installed and enabled Chrome channel answers; blocks on each channel's provider. */
    fun chrome(context: Context): List<ChromeReading> = CHROME_CHANNELS.mapNotNull { channel ->
        if (!enabled(context.packageManager, channel)) return@mapNotNull null
        ChromeReading(channel, chromeMode(state(context.contentResolver, channel)))
    }

    private fun enabled(packages: PackageManager, channel: String) = try {
        packages.getApplicationInfo(channel, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun state(resolver: ContentResolver, channel: String): Int? {
        val uri = Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(channel + PROVIDER).path(PATH).build()
        return try {
            resolver.query(uri, arrayOf(COLUMN), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(COLUMN)
                if (index >= 0 && cursor.moveToFirst()) cursor.getInt(index) else null
            }
        } catch (_: RuntimeException) {
            // A Chrome that refuses or dies during the query answers nothing.
            null
        }
    }

    /**
     * The system's choice of autofill service, preselecting pasejo; where
     * no screen answers that request, the passwords and passkeys settings
     * (Android 15 and later) or the settings app.
     */
    fun chooseService(activity: Activity) {
        val pasejo = Uri.parse("package:${activity.packageName}")
        val candidates = buildList {
            add(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(pasejo))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) add(Intent(Settings.ACTION_CREDENTIAL_PROVIDER).setData(pasejo))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        launchFirst(activity, candidates)
    }

    /**
     * Chrome's autofill settings in the channel [channel], through the
     * intent Chrome 135 and later answer; when that channel does not
     * answer, a chooser among the browsers that do.
     */
    fun openChrome(activity: Activity, channel: String) {
        val settings = Intent(Intent.ACTION_APPLICATION_PREFERENCES)
            .addCategory(Intent.CATEGORY_DEFAULT)
            .addCategory(Intent.CATEGORY_APP_BROWSER)
            .addCategory(Intent.CATEGORY_PREFERENCE)
        launchFirst(
            activity,
            listOf(Intent(settings).setPackage(channel), Intent.createChooser(settings, activity.getString(R.string.import_chrome_chooser))),
        )
    }

    private fun launchFirst(activity: Activity, intents: List<Intent>) {
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            }
        }
        Toast.makeText(activity, R.string.import_settings_missing, Toast.LENGTH_LONG).show()
    }
}
