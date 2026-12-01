package dev.zacx.muster.feature.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.AskAction
import dev.zacx.muster.core.model.PayloadV2Parser
import dev.zacx.muster.core.model.Push
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A connector request's notification draws muster's Approve and Deny as
 * buttons (muster docs/design/android.md, "The signed connector actions, as
 * built"), each built by the step-up action factory; without `actions` it is
 * the plain notification it always was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class ConnectorButtonsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val built = mutableListOf<Triple<String, Int, AskAction>>()
    private lateinit var notifier: AndroidNotifier

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        notifier = AndroidNotifier(
            app,
            LEGACY,
            action = { tag, i, _, _, a ->
                built += Triple(tag, i, a)
                PendingIntent.getActivity(app, i, Intent("test.STEP_UP").setData(Uri.parse("t:$tag#$i")), PendingIntent.FLAG_IMMUTABLE)
            },
        ) { tag, _ -> PendingIntent.getActivity(app, tag.hashCode(), Intent("test.OPEN"), PendingIntent.FLAG_IMMUTABLE) }
    }

    private val tag = "connector-17"
    private val posted = LEGACY.namespace(tag)

    private fun push(actions: String?) {
        val a = if (actions == null) "" else ",\"actions\":$actions"
        val p = PayloadV2Parser.parse(
            ("""{"v":2,"type":"connector","id":"17","tag":"$tag","title":"Connector request: worker-7",""" +
                """"body":"github — to open the release PR","url":"/connectors#connector-request-17"$a}""").encodeToByteArray(),
        )
        notifier.show((p as Push.Show).payload)
    }

    private fun shown(): Notification = shadowOf(nm).activeNotifications.single { it.tag == posted }.notification

    private fun labels(n: Notification) = n.actions.orEmpty().map { it.title.toString() }

    @Test
    fun approveAndDenyAreTheButtons() {
        push("""[{"id":"connector_approve","label":"Approve","target":"17"},{"id":"connector_deny","label":"Deny","target":"17"}]""")
        val n = shown()
        assertEquals(listOf("Approve", "Deny"), labels(n))
        assertEquals(
            listOf(
                Triple(posted, 0, AskAction(ActionId.CONNECTOR_APPROVE, "17", "Approve", null, AskAction.Kind.DECISION)),
                Triple(posted, 1, AskAction(ActionId.CONNECTOR_DENY, "17", "Deny", null, AskAction.Kind.DECISION)),
            ),
            built,
        )
        // Like an ask's: the buttons show on the lock screen (a tap still needs the unlock and the key).
        assertEquals(NotificationCompat.VISIBILITY_PUBLIC, n.visibility)
        assertEquals("github — to open the release PR", n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
    }

    /** No `actions` (an older muster, or a team's request): the plain notification, no buttons. */
    @Test
    fun withoutActionsItIsThePlainNotification() {
        push(null)
        val n = shown()
        assertEquals(emptyList<String>(), labels(n))
        assertTrue(built.isEmpty())
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, n.visibility)
        assertEquals("Connector request: worker-7", n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
    }
}
