package org.samesame.notes

import android.content.Context
import android.content.Intent

/**
 * Intents that hand this app a file or text to take in (VIEW, SEND, SEND_MULTIPLE). They are only ever acted on by
 * [ShareReceiveActivity], whose sheet shows what arrives and asks the user before anything is saved; no other activity
 * imports from such an intent, because any app can address an exported activity by class name.
 */
object IncomingIntents {

    /** True for `samesame://pair?...` browser-pairing deep links handled by Settings > Sync confirmation. */
    fun isPairingDeepLink(intent: Intent): Boolean =
        intent.action == Intent.ACTION_VIEW &&
            intent.data?.scheme == "samesame" &&
            intent.data?.host == "pair"

    /** The intents that carry something to take in. */
    fun isIncoming(intent: Intent): Boolean = when {
        isPairingDeepLink(intent) -> false
        intent.action == Intent.ACTION_VIEW ||
            intent.action == Intent.ACTION_SEND ||
            intent.action == Intent.ACTION_SEND_MULTIPLE -> true
        else -> false
    }

    /** The only flags a forwarded intent keeps: the URI grants the sender really gave, never more. */
    private const val GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    /**
     * [source] re-addressed to the "Save to SameSame" sheet, with its data, extras and clip (the URI grants travel with the
     * clip) and exactly the grant flags it arrived with: the read grant is NOT added, so a URI the sender could not hand
     * over (one only this app can read through its own persisted folder grant) is refused by the sheet.
     */
    fun forwardToReceive(context: Context, source: Intent): Intent =
        Intent(source).apply {
            setClass(context, ShareReceiveActivity::class.java)
            flags = source.flags and GRANT_FLAGS
        }

    /**
     * The package of the app that sent the user here (the activity's referrer host), or null: the referrer can be set by the
     * sender, so only a well-formed package name is kept.
     */
    fun sourceApp(referrerScheme: String?, referrerHost: String?): String? =
        referrerHost?.takeIf { referrerScheme == "android-app" && isPackageName(it) }

    private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*")

    internal fun isPackageName(value: String): Boolean = value.length <= MAX_PACKAGE_NAME && PACKAGE_NAME.matches(value)

    private const val MAX_PACKAGE_NAME = 255
}
