package org.samesame.notes

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncomingIntentsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val uri = Uri.parse("content://com.example.provider/documents/a.sdocx")

    @Test fun `only view and send intents carry something to take in`() {
        assertThat(IncomingIntents.isIncoming(Intent(Intent.ACTION_VIEW))).isTrue()
        assertThat(IncomingIntents.isIncoming(Intent(Intent.ACTION_SEND))).isTrue()
        assertThat(IncomingIntents.isIncoming(Intent(Intent.ACTION_SEND_MULTIPLE))).isTrue()
        assertThat(IncomingIntents.isIncoming(Intent(Intent.ACTION_MAIN))).isFalse()
        assertThat(IncomingIntents.isIncoming(Intent())).isFalse()
    }

    @Test fun `samesame pair deep links are routed to pairing confirmation instead of file import`() {
        val pairIntent = Intent(Intent.ACTION_VIEW, Uri.parse("samesame://pair?v=1&s=https%3A%2F%2Fa&a=v1&id=ps1&pk=abc"))
        assertThat(IncomingIntents.isPairingDeepLink(pairIntent)).isTrue()
        assertThat(IncomingIntents.isIncoming(pairIntent)).isFalse()

        val otherScheme = Intent(Intent.ACTION_VIEW, Uri.parse("https://other-cloud.example.com/pair"))
        assertThat(IncomingIntents.isPairingDeepLink(otherScheme)).isFalse()
        assertThat(IncomingIntents.isIncoming(otherScheme)).isTrue()
    }

    @Test fun `a forged intent for the main screen is re-addressed to the sheet that asks the user`() {
        val forged = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setClassName(context.packageName, MainActivity::class.java.name)
            .setType("application/pdf")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri))
        forged.clipData = ClipData.newRawUri(null, uri)

        val forwarded = IncomingIntents.forwardToReceive(context, forged)

        assertThat(forwarded.component?.className).isEqualTo(ShareReceiveActivity::class.java.name)
        assertThat(forwarded.action).isEqualTo(Intent.ACTION_SEND_MULTIPLE)
        assertThat(forwarded.type).isEqualTo("application/pdf")
        assertThat(forwarded.clipData?.getItemAt(0)?.uri).isEqualTo(uri)
        assertThat(forwarded.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).containsExactly(uri)
    }

    @Test fun `forwarding never adds a read grant the sender did not give`() {
        val noGrant = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val forwarded = IncomingIntents.forwardToReceive(context, noGrant)
        assertThat(forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isEqualTo(0)
        assertThat(forwarded.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK).isEqualTo(0)

        val granted = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertThat(IncomingIntents.forwardToReceive(context, granted).flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
    }

    @Test fun `the main screen has no file intent filter and the sheet has them`() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity")
        fun actionsOf(name: String): List<String> {
            for (i in 0 until activities.length) {
                val activity = activities.item(i) as Element
                if (activity.getAttribute("android:name") != name) continue
                val actions = activity.getElementsByTagName("action")
                return (0 until actions.length).map { (actions.item(it) as Element).getAttribute("android:name") }
            }
            error("no activity $name")
        }
        assertThat(actionsOf(".MainActivity")).containsExactly(
            "android.intent.action.MAIN", "android.intent.action.VIEW",
        )
        // MainActivity's only VIEW filter is strictly the samesame://pair deep link (no file/content filters).
        val mainActivity = (0 until activities.length)
            .map { activities.item(it) as Element }
            .first { it.getAttribute("android:name") == ".MainActivity" }
        val mainData = mainActivity.getElementsByTagName("data")
        assertThat(mainData.length).isEqualTo(1)
        val pairData = mainData.item(0) as Element
        assertThat(pairData.getAttribute("android:scheme")).isEqualTo("samesame")
        assertThat(pairData.getAttribute("android:host")).isEqualTo("pair")
        assertThat(pairData.getAttribute("android:mimeType")).isEmpty()

        assertThat(actionsOf(".ShareReceiveActivity")).containsAtLeast(
            "android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE", "android.intent.action.VIEW",
        )
    }

    @Test fun `the source app is kept only when it is a well formed package name`() {
        assertThat(IncomingIntents.sourceApp("android-app", "com.google.android.apps.docs")).isEqualTo("com.google.android.apps.docs")
        assertThat(IncomingIntents.sourceApp("android-app", "com.example.app_2")).isEqualTo("com.example.app_2")
        assertThat(IncomingIntents.sourceApp("https", "com.example.app")).isNull()
        assertThat(IncomingIntents.sourceApp("android-app", "evil host/<b>")).isNull()
        assertThat(IncomingIntents.sourceApp("android-app", "")).isNull()
        assertThat(IncomingIntents.sourceApp("android-app", null)).isNull()
        assertThat(IncomingIntents.sourceApp("android-app", "a".repeat(256))).isNull()
        assertThat(IncomingIntents.sourceApp("android-app", "com.example\nnew line")).isNull()
    }
}
