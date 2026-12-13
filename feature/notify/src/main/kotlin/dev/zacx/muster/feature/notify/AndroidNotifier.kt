package dev.zacx.muster.feature.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.zacx.muster.core.model.AskAction
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.model.AskPush
import dev.zacx.muster.core.model.DraftButtons
import dev.zacx.muster.core.model.NotificationSink
import dev.zacx.muster.core.model.PayloadV2
import dev.zacx.muster.core.model.ShownDraft
import java.util.UUID

/**
 * Draws payload-v2 notifications.
 *
 * - The lines as sent: title and body are muster's own (WHO and WHERE for most
 *   events; the question and its options for an ask and a held question,
 *   muster's operator decision "Full text always"). The body is drawn whole
 *   with BigTextStyle, on the lock screen too, and the app adds no text of its
 *   own to it. A waiting session's body is muster's summary line, so it stays
 *   summary only.
 * - An ask (`ask` in the payload) is VISIBILITY_PUBLIC: its full text and its
 *   buttons show on the lock screen (a tap still needs the unlock and the
 *   step-up key). Everything else is VISIBILITY_PRIVATE with a public version
 *   of the same lines.
 * - 🔴 An officer draft's card (`draft` in the payload, [DraftShow]) is drawn
 *   first WITHOUT buttons; [drafts] reads its whole text and its image through
 *   the card and checks both against the push's hashes, and only then is it
 *   redrawn in place ([showDrawn]) with the text, the image and the card's
 *   buttons, each carrying the hashes drawn ([DraftButtons]). A draft that
 *   could not be read, checked or decoded keeps no button: its tap opens the
 *   card.
 * - An ask's buttons ([AskPush.buttons]) are PendingIntents from [action],
 *   which the app module points straight at the step-up activity. A
 *   connector request's Approve and Deny are drawn the same way, and its
 *   notification is VISIBILITY_PUBLIC like an ask's, so the buttons show on
 *   the lock screen too (a tap still needs the unlock and the step-up key).
 *   Its lines are muster's WHO and WHERE (the agent, the connector and its
 *   reason), the same lines its public version showed before.
 * - One notification per tag: a later push with the same tag replaces it, and
 *   a `resolved` withdrawal cancels it by tag, as the web worker does. A
 *   re-push marked `update` replaces it WITHOUT alerting again
 *   ([onlyAlertOnce]); a first push alerts.
 * - 🔴 RESPECT THE SWIPE ([DismissedTags]): an `update` for a tag the USER
 *   dismissed (swiped away, cleared all — recorded by its delete intent) is
 *   DROPPED, never posted, silently or not. A push that is not an update
 *   shows again and clears the mark; a withdrawal clears it too. An `update`
 *   for a tag with nothing showing for any other reason (its first push never
 *   arrived, the app cancelled it) is posted SILENT: onlyAlertOnce quiets only
 *   a notification that is still showing.
 * - [tap] builds the tap PendingIntent (immutable, explicit) for a path on
 *   the muster origin; the app module owns the activity it opens.
 * - 🔴 One notifier per muster server ([tenant]; muster
 *   docs/design/multi-tenant.md, "Notifications, taps and deep links"): every
 *   notification carries that server's label as its subtext (on the lock
 *   screen too) and its colour, posts to that server's channels in its
 *   channel group, and is tagged `<tenant>:<server tag>`, so equal tags from
 *   two servers never replace each other. The app builds [tap] and [action]
 *   for this tenant only, so a tap opens this server and a button signs for
 *   it, never for "the current one".
 * - The tenant's logo ([branding], muster `/api/instance`) is the large icon,
 *   on the lock-screen public version too, so two servers' notifications are
 *   told apart at a glance; the small icon stays the app's. No cached logo
 *   (an older server, none set, not fetched yet, refused) is no large icon.
 *   Drawing never waits for the network.
 */
class AndroidNotifier(
    private val context: Context,
    val tenant: NotifyTenant,
    /** An ask button's PendingIntent; null draws no buttons. */
    private val action: ActionIntents? = null,
    /** This tenant's logo; null shows none. */
    private val branding: NotifyBranding? = null,
    /** Reads and checks an officer draft's card's draft; null: such a card never gets a button. */
    private val drafts: DraftLoader? = null,
    /** The user's dismissals (respect the swipe). */
    private val dismissed: DismissedTags = DismissedTags.of(context),
    private val tap: (tag: String, path: String?) -> PendingIntent,
) : NotificationSink {

    /** A tenant's logo on its notifications. */
    fun interface NotifyBranding {
        /** The tenant's cached logo, decoded with bounds, or null. Local only: never the network. */
        fun largeIcon(): Bitmap?
    }

    /** The large icon, or null; a failing lookup is no icon, never a lost notification. */
    private fun largeIcon(): Bitmap? = runCatching { branding?.largeIcon() }.getOrNull()

    /**
     * What the phone drew of an officer draft's card: the draft's whole
     * [body], its [picture] (null for a text-only draft), and [shown], the
     * hashes of exactly those, which the card's buttons carry to be signed.
     */
    class DrawnDraft(val body: String, val picture: Bitmap?, val shown: ShownDraft)

    /**
     * Starts reading the draft of the card [payload] (core/net DraftFetch),
     * checking it and decoding its image as WORK THAT OUTLIVES THE PUSH (the
     * app's expedited DraftDrawWorker: the push's wake lock is gone when
     * onMessage returns, and Doze holds the network until a window). The work
     * ends by calling [showDrawn] with [tag], [key] and what it drew — or
     * null: nothing drawn, so no button.
     */
    fun interface DraftLoader {
        fun load(tag: String, key: String, payload: PayloadV2)
    }

    /** Builds the PendingIntent for button [index] of the notification under [tag]. */
    fun interface ActionIntents {
        fun intent(tag: String, index: Int, title: String, path: String?, a: AskAction): PendingIntent
    }

    override fun show(payload: PayloadV2) {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val tag = tenant.namespace(tagOf(payload))
        if (payload.update) {
            // The user swiped it away: an update never brings it back.
            if (dismissed.isDismissed(tag)) return
        } else {
            // A genuine new alert for the tag: it shows, and the swipe is
            // forgotten.
            dismissed.clear(tag)
        }
        // An update with nothing showing for another reason (its first push
        // never arrived, the app cancelled it) is posted SILENT: onlyAlertOnce
        // only quiets a notification that is still showing, and dropping it
        // instead would lose a question whose first push was lost.
        val silent = payload.update && active(tag) == null
        Channels.ensure(context, tenant)
        val channel = tenant.channel(Channels.forType(payload.type))
        val icon = largeIcon()
        val b = base(channel, payload, icon)
            .setSilent(silent)
            .setContentIntent(tap(tag, payload.path))
            .setDeleteIntent(DismissedTags.deleteIntent(context, tag))
            .setAutoCancel(true)
            .addExtras(Bundle().apply { putString(EXTRA_QUESTION, payload.body) })
        val ask = payload.ask
        val draft = payload.draft
        // A draft card's load key: only the load this push started may
        // redraw it (showDrawn), never a slower one of an older push.
        val key = if (ask != null && draft != null) UUID.randomUUID().toString() else null
        key?.let { b.addExtras(Bundle().apply { putString(EXTRA_DRAFT_KEY, it) }) }
        if (ask != null) {
            b.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            // An officer draft's card: no button until its draft is drawn
            // (DraftButtons), below.
            addButtons(b, tag, payload, ask, null)
        } else {
            b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(base(channel, payload, icon).build())
        }
        post(nm, tag, b.build())
        if (key != null) {
            val loader = drafts
            if (loader == null) showDrawn(tag, key, payload, null) else loader.load(tag, key, payload)
        }
    }

    /** [ask]'s buttons on [b], as [DraftButtons] allows them given what was [drawn]. */
    private fun addButtons(b: NotificationCompat.Builder, tag: String, payload: PayloadV2, ask: AskPush, drawn: ShownDraft?) {
        val intents = action ?: return
        DraftButtons.of(ask, payload.draft, drawn).forEachIndexed { i, a ->
            b.addAction(NotificationCompat.Action.Builder(0, a.label, intents.intent(tag, i, payload.title, payload.path, a)).build())
        }
    }

    /**
     * An officer draft's card, once its draft was read ([DraftLoader]):
     * redrawn in place WITHOUT alerting again, with the card's buttons, each
     * carrying [drawn]'s hashes.
     *
     * - 🔴 THE WHOLE TEXT WITH THE IMAGE. No standard style shows a big
     *   picture AND several lines of text (BigPictureStyle's summary is one
     *   line), so a draft with an image is a DecoratedCustomViewStyle whose
     *   expanded view is the image (at most [DRAFT_PICTURE_MAX_DP] tall) over
     *   the draft's text in a TextView with no line limit; collapsed it is the
     *   text's first line. A text-only draft is BigTextStyle.
     * - 🔴 LOCKED, THE CARD'S TEXT ONLY (owner decision 2026-12-13, "Hide
     *   image when locked"): the drawn notification is VISIBILITY_PRIVATE, and
     *   its public version — what a lock screen that hides sensitive content
     *   shows — is the card's text as muster sent it, with no image and no
     *   button. The phone's own lock-screen setting decides which one shows.
     * - [drawn] null (not read, not the push's, not decodable): the card's
     *   text as sent, a line saying to open it, and NO button (public, as the
     *   first drawing was).
     * - Only while THIS push's notification still shows ([key]): a swipe, a
     *   withdrawal, a tapped button or a newer push of the tag meanwhile is
     *   never undone by a slower load.
     */
    fun showDrawn(tag: String, key: String, payload: PayloadV2, drawn: DrawnDraft?) {
        val ask = payload.ask ?: return
        val shown = active(tag) ?: return
        if (shown.extras?.getString(EXTRA_DRAFT_KEY) != key) return
        val nm = NotificationManagerCompat.from(context)
        Channels.ensure(context, tenant)
        val channel = tenant.channel(Channels.forType(payload.type))
        val icon = largeIcon()
        val text = drawn?.body ?: (payload.body + "\n\n" + DRAFT_NOT_LOADED)
        val b = base(channel, payload, icon)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(tap(tag, payload.path))
            .setDeleteIntent(DismissedTags.deleteIntent(context, tag))
            .setAutoCancel(true)
            .addExtras(
                Bundle().apply {
                    putString(EXTRA_QUESTION, text)
                    putString(EXTRA_DRAFT_KEY, key)
                },
            )
        val picture = drawn?.picture
        if (picture != null) {
            val rv = RemoteViews(context.packageName, R.layout.muster_draft_expanded)
            rv.setImageViewBitmap(R.id.draft_picture, picture)
            rv.setTextViewText(R.id.draft_text, text)
            b.setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomBigContentView(rv)
        } else {
            b.setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        if (drawn != null) {
            // The card's text as muster sent it, no image, no button: what a
            // lock screen that hides sensitive content shows.
            b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(base(channel, payload, icon).build())
        } else {
            b.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        }
        addButtons(b, tag, payload, ask, drawn?.shown)
        post(nm, tag, b.build())
    }

    /**
     * What a tapped button came to, shown in the notification under [tag]
     * (the namespaced tag the button was built with):
     * [AskOutcome.Done] removes it; [AskOutcome.Gone] keeps the question with
     * [AskOutcome.Gone.message] and no buttons; [AskOutcome.Failed] keeps the
     * question AND its buttons, with the message above the question, so the
     * user can try again. Never alerts. When the notification is no longer
     * showing: a Gone outcome posts nothing (the question is settled and the
     * user already let it go); a Failed one posts a SILENT notification that
     * says it (tapping it opens [path]) — unless [ifShowing]: then an outcome
     * only ever updates a notification that is still showing, and posts
     * nothing once the user let it go.
     */
    fun showOutcome(tag: String, title: String, path: String?, outcome: AskOutcome, ifShowing: Boolean = false) {
        val nm = NotificationManagerCompat.from(context)
        if (outcome is AskOutcome.Done) {
            nm.cancel(tag, ID)
            return
        }
        val message = when (outcome) {
            is AskOutcome.Gone -> outcome.message
            is AskOutcome.Failed -> outcome.message
            AskOutcome.Done -> return
        }
        val shown = active(tag)
        if (shown == null && (outcome is AskOutcome.Gone || ifShowing)) return
        // The body as muster sent it, never a previous outcome's text: two
        // failures in a row say the latest reason once.
        val question = shown?.extras?.getString(EXTRA_QUESTION)
        val text = if (question.isNullOrEmpty()) message else "$message\n\n$question"
        val n = if (shown != null && outcome is AskOutcome.Failed) {
            // The same notification, buttons and all, with the reason first.
            // A drawn draft keeps its image: its custom expanded view is the
            // notification's own and survives the style (a BigTextStyle does
            // not inline a custom view, so build() keeps the existing one),
            // and so do its lock-screen version and its buttons' hashes
            // (DraftCardTest.aFailedTapKeepsTheImageItsButtonsSign).
            Notification.Builder.recoverBuilder(context, shown)
                .setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .build()
        } else {
            // Gone over a showing question (no buttons: it cannot be acted
            // on), or a failure with nothing showing any more: a new
            // notification that says it. Silent either way: with nothing
            // showing, onlyAlertOnce has nothing to replace and would alert.
            // (A recovered builder cannot drop actions: build() keeps the old
            // ones when the new list is empty.)
            Channels.ensure(context, tenant)
            NotificationCompat.Builder(context, tenant.channel(Channels.ASKS))
                .setSmallIcon(R.drawable.ic_stat_muster)
                .setLargeIcon(largeIcon())
                .setSubText(tenant.label)
                .setColor(tenant.colour)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setContentIntent(tap(tag, path))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .build()
        }
        post(nm, tag, n)
    }

    private fun post(nm: NotificationManagerCompat, tag: String, n: Notification) {
        if (!nm.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            nm.notify(tag, ID, n)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS was revoked between the check and the post.
        }
    }

    /** The notification showing under [tag], or null. */
    private fun active(tag: String): Notification? =
        context.getSystemService(NotificationManager::class.java)
            ?.activeNotifications?.firstOrNull { it.tag == tag && it.id == ID }?.notification

    /**
     * muster withdrew [serverTag] (`resolved`): clears this tenant's
     * notification under it. The legacy tenant also clears the bare tag, for
     * a notification drawn before the upgrade.
     */
    override fun withdraw(serverTag: String) {
        val nm = NotificationManagerCompat.from(context)
        nm.cancel(tenant.namespace(serverTag), ID)
        if (tenant.legacy) nm.cancel(serverTag, ID)
        // Its thing is gone: a later push under the tag is news again.
        dismissed.clear(tenant.namespace(serverTag))
    }

    /**
     * The stale-notification sweep for this tenant ([StaleSweep]): asks
     * [stale] which of the attention notifications it shows are about
     * something settled, and withdraws exactly those, as a withdrawal push
     * would. [stale] is the server's answer, or null when there is no usable
     * one (offline, refused, a 5xx): then nothing is withdrawn. Nothing
     * showing asks nothing. Blocking: call it off the main thread. Returns the
     * withdrawn server tags.
     */
    fun sweepStale(stale: (List<String>) -> List<String>?): List<String> {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return emptyList()
        val showing = runCatching { nm.activeNotifications.filter { it.id == ID }.map { it.tag } }.getOrNull() ?: return emptyList()
        val asked = StaleSweep.ask(tenant, showing)
        if (asked.isEmpty()) return emptyList()
        val answer = runCatching { stale(asked) }.getOrNull() ?: return emptyList()
        val gone = StaleSweep.toWithdraw(asked, answer)
        gone.forEach(::withdraw)
        return gone
    }

    /** The tenant was removed: every notification of its is cleared. */
    fun cancelAll() {
        dismissed.clearPrefix(tenant.namespace(""))
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val prefix = tenant.namespace("")
        nm.activeNotifications.filter { it.id == ID && it.tag?.startsWith(prefix) == true }.forEach { nm.cancel(it.tag, ID) }
    }

    private fun base(channel: String, p: PayloadV2, largeIcon: Bitmap?) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_stat_muster)
        .setLargeIcon(largeIcon)
        // Which server: on the notification and on its lock-screen public version.
        .setSubText(tenant.label)
        .setColor(tenant.colour)
        .setContentTitle(p.title)
        .setContentText(p.body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(p.body))
        .setCategory(if (channel == tenant.channel(Channels.ASKS)) Notification.CATEGORY_REMINDER else Notification.CATEGORY_STATUS)
        .setOnlyAlertOnce(onlyAlertOnce(p))

    companion object {
        /** Every notification uses this id; the tag tells them apart. */
        const val ID = 1

        /** The extra holding the body as muster sent it, for an outcome's text. */
        private const val EXTRA_QUESTION = "dev.zacx.muster.QUESTION"

        /** The extra naming the load a draft card's push started (showDrawn redraws only for it). */
        const val EXTRA_DRAFT_KEY = "dev.zacx.muster.DRAFT_KEY"

        /** The tallest the draft's image is drawn in the expanded notification. */
        const val DRAFT_PICTURE_MAX_DP = 128

        /** Follows a draft card's text when its draft could not be drawn: it has no button. */
        const val DRAFT_NOT_LOADED = "Open it to review: this phone could not show the whole draft."

        /**
         * A re-push of the same tag marked `update` (an ask's suggested
         * replies arrived) must not buzz a second time; a first push alerts.
         */
        fun onlyAlertOnce(p: PayloadV2): Boolean = p.update

        /** The server's tag for [p] (namespaced per tenant by [NotifyTenant.namespace] before posting). */
        fun tagOf(p: PayloadV2): String = p.tag ?: "muster:${p.type}:${p.id ?: p.title.hashCode()}"
    }
}
