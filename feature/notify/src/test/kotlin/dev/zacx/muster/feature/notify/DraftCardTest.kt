package dev.zacx.muster.feature.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.AskAction
import dev.zacx.muster.core.model.DraftShow
import dev.zacx.muster.core.model.PayloadV2Parser
import dev.zacx.muster.core.model.Push
import dev.zacx.muster.core.model.ShownDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * An officer draft's card (payload v2 `draft`): drawn first with NO button,
 * then — once its draft was read and checked — in place with the draft's
 * whole text, its image and the card's buttons, each carrying the hashes
 * drawn. A draft that could not be drawn keeps no button.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class DraftCardTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val built = mutableListOf<AskAction>()
    private val loads = mutableListOf<Pair<Long, DraftShow>>()
    private var pending: ((AndroidNotifier.DrawnDraft?) -> Unit)? = null

    private val body = "1".repeat(64)
    private val img = "2".repeat(64)
    private val tag = "attention-ask-77"
    private val posted = LEGACY.namespace(tag)
    private val wholeText = "The whole post, longer than the notification's line: " + "it goes on. ".repeat(20)

    private fun notifier(loader: AndroidNotifier.DraftLoader?) = AndroidNotifier(
        app,
        LEGACY,
        action = { t, i, _, _, a ->
            built += a
            PendingIntent.getActivity(app, i, Intent("test.STEP_UP").setData(Uri.parse("t:$t#$i")), PendingIntent.FLAG_IMMUTABLE)
        },
        drafts = loader,
    ) { t, _ -> PendingIntent.getActivity(app, t.hashCode(), Intent("test.OPEN"), PendingIntent.FLAG_IMMUTABLE) }

    private val recording = AndroidNotifier.DraftLoader { id, d, done -> loads += id to d; pending = done }

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun push(n: AndroidNotifier, draft: String = ""","draft":{"body_sha256":"$body","media":["$img"]}""") {
        val p = PayloadV2Parser.parse(
            """{"v":2,"type":"attention","id":"ask-77","tag":"$tag","title":"marketing drafted this. Send it?","body":"The whole post, longer…",
                "url":"/attention?tab=drafts#draft-5","ask":{"id":77,"options":["Approve","Reject"]},
                "actions":[{"id":"ask_answer","target":"77","option":0},{"id":"ask_answer","target":"77","option":1}]$draft}""".encodeToByteArray(),
        )
        n.show((p as Push.Show).payload)
    }

    private fun shown(): Notification? = shadowOf(nm).activeNotifications.singleOrNull { it.tag == posted }?.notification

    private fun labels(n: Notification?) = n?.actions.orEmpty().map { it.title.toString() }

    @Test
    fun aDraftCardHasNoButtonUntilItsDraftIsDrawn() {
        push(notifier(recording))
        assertEquals(listOf(77L to DraftShow(body, listOf(img))), loads)
        assertEquals(emptyList<String>(), labels(shown()))
        assertTrue(built.isEmpty())
    }

    @Test
    fun aDrawnDraftShowsItsImageAndWholeTextAndSignsWhatItDrew() {
        push(notifier(recording))
        val drew = ShownDraft(body, listOf(img))
        val picture = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
        pending!!(AndroidNotifier.DrawnDraft(wholeText, picture, drew))
        val n = shown()!!
        assertEquals(listOf("Approve", "Reject"), labels(n))
        assertEquals(listOf("Approve" to drew, "Reject" to drew), built.map { it.answer to it.shown })
        assertEquals(Notification.BigPictureStyle::class.java.name, n.extras.getString(Notification.EXTRA_TEMPLATE))
        assertNotNull(n.extras.get(Notification.EXTRA_PICTURE) ?: n.extras.get("android.pictureIcon"))
        assertEquals(wholeText, n.extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT).toString())
        assertEquals(wholeText, n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        // Redrawn in place, never a second alert.
        assertTrue(n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun aTextOnlyDraftIsDrawnWhole() {
        push(notifier(recording), ""","draft":{"body_sha256":"$body","media":[]}""")
        pending!!(AndroidNotifier.DrawnDraft(wholeText, null, ShownDraft(body, emptyList())))
        val n = shown()!!
        assertEquals(Notification.BigTextStyle::class.java.name, n.extras.getString(Notification.EXTRA_TEMPLATE))
        assertEquals(wholeText, n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals(listOf("Approve", "Reject"), labels(n))
    }

    /** Not drawn (nothing read, another version, no loader): the card's line, a line to open it, NO button. */
    @Test
    fun aDraftThatCouldNotBeDrawnHasNoButton() {
        push(notifier(recording))
        pending!!(null)
        assertEquals(emptyList<String>(), labels(shown()))
        assertTrue(shown()!!.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().endsWith(AndroidNotifier.DRAFT_NOT_LOADED))

        built.clear()
        pending = null
        push(notifier(recording))
        pending!!(AndroidNotifier.DrawnDraft(wholeText, null, ShownDraft("9".repeat(64), listOf(img))))
        assertEquals(emptyList<String>(), labels(shown()))
        assertTrue(built.isEmpty())

        push(notifier(null))
        assertEquals(emptyList<String>(), labels(shown()))
    }

    /** The user swiped it away while its draft was read: it does not come back. */
    @Test
    fun aDraftDrawnAfterTheSwipeIsNotPosted() {
        push(notifier(recording))
        nm.cancel(posted, AndroidNotifier.ID)
        pending!!(AndroidNotifier.DrawnDraft(wholeText, null, ShownDraft(body, listOf(img))))
        assertNull(shown())
    }

    /** A card with no draft is today's: its buttons at once, nothing to read. */
    @Test
    fun aCardWithoutADraftKeepsItsButtons() {
        push(notifier(recording), "")
        assertTrue(loads.isEmpty())
        assertEquals(listOf("Approve", "Reject"), labels(shown()))
        assertTrue(built.all { it.shown == null })
    }
}
