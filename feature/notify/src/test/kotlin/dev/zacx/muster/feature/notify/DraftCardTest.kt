package dev.zacx.muster.feature.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.AskAction
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.model.PayloadV2
import dev.zacx.muster.core.model.PayloadV2Parser
import dev.zacx.muster.core.model.Push
import dev.zacx.muster.core.model.ShownDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * drawn; on a lock screen that hides sensitive content, the card's text only.
 * A draft that could not be drawn keeps no button.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class DraftCardTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val built = mutableListOf<AskAction>()

    /** Each load the notifier started: the tag, its key, the card. */
    private val loads = mutableListOf<Triple<String, String, PayloadV2>>()

    private val body = "1".repeat(64)
    private val img = "2".repeat(64)
    private val tag = "attention-ask-77"
    private val posted = LEGACY.namespace(tag)
    private val cardText = "The whole post, longer…"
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

    private val recording = AndroidNotifier.DraftLoader { t, k, p -> loads += Triple(t, k, p) }
    private val n by lazy { notifier(recording) }

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun push(to: AndroidNotifier = n, draft: String = ""","draft":{"body_sha256":"$body","media":["$img"]}""") {
        val p = PayloadV2Parser.parse(
            """{"v":2,"type":"attention","id":"ask-77","tag":"$tag","title":"marketing drafted this. Send it?","body":"$cardText",
                "url":"/attention?tab=drafts#draft-5","ask":{"id":77,"options":["Approve","Reject"]},
                "actions":[{"id":"ask_answer","target":"77","option":0},{"id":"ask_answer","target":"77","option":1}]$draft}""".encodeToByteArray(),
        )
        to.show((p as Push.Show).payload)
    }

    /** Completes load [i] (the latest by default) with [drawn]. */
    private fun complete(drawn: AndroidNotifier.DrawnDraft?, i: Int = loads.lastIndex) {
        val (t, k, p) = loads[i]
        n.showDrawn(t, k, p, drawn)
    }

    private fun shown(): Notification? = shadowOf(nm).activeNotifications.singleOrNull { it.tag == posted }?.notification

    private fun labels(x: Notification?) = x?.actions.orEmpty().map { it.title.toString() }

    private fun picture() = Bitmap.createBitmap(40, 30, Bitmap.Config.RGB_565)

    private fun drawnWithPicture() = AndroidNotifier.DrawnDraft(wholeText, picture(), ShownDraft(body, listOf(img)))

    /** The expanded custom view, inflated as the shade would. */
    private fun expanded(x: Notification): View {
        @Suppress("DEPRECATION")
        val rv = assertNotNullAnd(x.bigContentView)
        return rv.apply(app, FrameLayout(app))
    }

    private fun <T> assertNotNullAnd(v: T?): T {
        assertNotNull(v)
        return v!!
    }

    @Test
    fun aDraftCardHasNoButtonUntilItsDraftIsDrawn() {
        push()
        assertEquals(1, loads.size)
        assertEquals(posted, loads.single().first)
        assertEquals(emptyList<String>(), labels(shown()))
        assertTrue(built.isEmpty())
    }

    /**
     * Drawn: the image over the WHOLE text (a TextView with no line limit and
     * no ellipsis) in the expanded view, the text as the collapsed line, and
     * the buttons carrying what was drawn; redrawn without a second alert.
     */
    @Test
    fun aDrawnDraftShowsItsImageOverItsWholeTextAndSignsWhatItDrew() {
        push()
        complete(drawnWithPicture())
        val x = shown()!!
        assertEquals(listOf("Approve", "Reject"), labels(x))
        val drew = ShownDraft(body, listOf(img))
        assertEquals(listOf("Approve" to drew, "Reject" to drew), built.map { it.answer to it.shown })
        val v = expanded(x)
        val text = v.findViewById<TextView>(R.id.draft_text)
        assertEquals(wholeText, text.text.toString())
        assertEquals(Int.MAX_VALUE, text.maxLines)
        assertNull(text.ellipsize)
        val image = v.findViewById<ImageView>(R.id.draft_picture)
        assertTrue((image.drawable as BitmapDrawable).bitmap.width == 40)
        assertEquals(wholeText, x.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(x.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    /**
     * 🔴 Locked (owner decision 2026-12-13, "Hide image when locked"): the
     * drawn card is PRIVATE, and its public version — what a lock screen that
     * hides sensitive content shows — is the card's text as muster sent it,
     * with no image, no custom view and no button.
     */
    @Test
    fun onALockScreenTheDrawnCardShowsItsTextOnly() {
        push()
        complete(drawnWithPicture())
        val x = shown()!!
        assertEquals(Notification.VISIBILITY_PRIVATE, x.visibility)
        val pub = assertNotNullAnd(x.publicVersion)
        assertEquals(0, pub.actions.orEmpty().size)
        @Suppress("DEPRECATION")
        assertNull(pub.bigContentView)
        assertNull(pub.extras.get(Notification.EXTRA_PICTURE))
        assertEquals(cardText, pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertFalse(pub.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("it goes on"))
    }

    @Test
    fun aTextOnlyDraftIsDrawnWholeAndPrivateToo() {
        push(draft = ""","draft":{"body_sha256":"$body","media":[]}""")
        complete(AndroidNotifier.DrawnDraft(wholeText, null, ShownDraft(body, emptyList())))
        val x = shown()!!
        assertEquals(Notification.BigTextStyle::class.java.name, x.extras.getString(Notification.EXTRA_TEMPLATE))
        assertEquals(wholeText, x.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals(listOf("Approve", "Reject"), labels(x))
        assertEquals(Notification.VISIBILITY_PRIVATE, x.visibility)
        assertEquals(0, x.publicVersion!!.actions.orEmpty().size)
    }

    /** Not drawn (nothing read, another version, no loader): the card's line, a line to open it, NO button. */
    @Test
    fun aDraftThatCouldNotBeDrawnHasNoButton() {
        push()
        complete(null)
        assertEquals(emptyList<String>(), labels(shown()))
        assertTrue(shown()!!.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().endsWith(AndroidNotifier.DRAFT_NOT_LOADED))

        built.clear()
        push()
        complete(AndroidNotifier.DrawnDraft(wholeText, null, ShownDraft("9".repeat(64), listOf(img))))
        assertEquals(emptyList<String>(), labels(shown()))
        assertTrue(built.isEmpty())

        push(notifier(null))
        assertEquals(emptyList<String>(), labels(shown()))
    }

    /**
     * A newer push of the same tag: the older push's load, finishing late —
     * failed, or drawn — never redraws over it; the newer one's does.
     */
    @Test
    fun aLateLoadOfAnOlderPushNeverRedrawsANewerOne() {
        push()
        push()
        assertEquals(2, loads.size)
        assertNotEquals(loads[0].second, loads[1].second)
        complete(drawnWithPicture(), 1)
        assertEquals(listOf("Approve", "Reject"), labels(shown()))
        complete(null, 0)
        assertEquals(listOf("Approve", "Reject"), labels(shown()))
        assertFalse(shown()!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(AndroidNotifier.DRAFT_NOT_LOADED))
    }

    /** The user swiped it away while its draft was read: it does not come back. */
    @Test
    fun aDraftDrawnAfterTheSwipeIsNotPosted() {
        push()
        nm.cancel(posted, AndroidNotifier.ID)
        complete(drawnWithPicture())
        assertNull(shown())
    }

    /**
     * INVARIANT GUARD (the rebuild already keeps a custom expanded view, so no
     * code of this PR is needed for it; it pins it against a later change to
     * the outcome's rebuild). A tap that failed (retry it) on a drawn card keeps the card as drawn —
     * its image, its buttons carrying the hashes of that image, its lock-screen
     * version — with the reason as its line.
     */
    @Test
    fun aFailedTapKeepsTheImageItsButtonsSign() {
        push()
        complete(drawnWithPicture())
        n.showOutcome(posted, "marketing drafted this. Send it?", null, AskOutcome.Failed("Not sent: the confirmation expired. Tap the button again."))
        val x = shown()!!
        assertEquals(listOf("Approve", "Reject"), labels(x))
        assertEquals("Not sent: the confirmation expired. Tap the button again.", x.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val image = expanded(x).findViewById<ImageView>(R.id.draft_picture)
        assertNotNull((image.drawable as? BitmapDrawable)?.bitmap)
        assertEquals(Notification.VISIBILITY_PRIVATE, x.visibility)
        assertEquals(0, x.publicVersion!!.actions.orEmpty().size)
    }

    /** A card with no draft is today's: its buttons at once, nothing to read. */
    @Test
    fun aCardWithoutADraftKeepsItsButtons() {
        push(draft = "")
        assertTrue(loads.isEmpty())
        assertEquals(listOf("Approve", "Reject"), labels(shown()))
        assertTrue(built.all { it.shown == null })
        assertEquals(Notification.VISIBILITY_PUBLIC, shown()!!.visibility)
    }
}
