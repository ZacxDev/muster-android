package dev.zacx.muster.feature.notify

import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.PayloadV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The two pure halves of the sweep: which tags are asked about, which are withdrawn. */
class StaleSweepTagsTest {
    private val other = NotifyTenant("t2", "b.example.test", 0, legacy = false)

    @Test
    fun onlyThisTenantsAttentionTagsAreAskedAboutAsTheServerSentThem() {
        val active = listOf(
            "t2:attention-ask-1", "t2:task-4-done", "t2:attention-episode-9", "default:attention-ask-7",
            "attention-ask-8", "t2:attention-", null, "t2:attention-ask-1", "t22:attention-ask-3",
        )
        assertEquals(listOf("attention-ask-1", "attention-episode-9"), StaleSweep.ask(other, active))
    }

    @Test
    fun theLegacyTenantAlsoAsksAboutItsBarePreUpgradeTags() {
        val active = listOf("default:attention-ask-7", "attention-ask-8", "t2:attention-ask-1", "task-4-done")
        assertEquals(listOf("attention-ask-7", "attention-ask-8"), StaleSweep.ask(LEGACY, active))
    }

    @Test
    fun atMostMusterSLimitIsAsked() {
        val active = (1..100).map { "t2:attention-ask-$it" }
        val asked = StaleSweep.ask(other, active)
        assertEquals(StaleSweep.MAX_TAGS, asked.size)
        assertEquals("attention-ask-1", asked.first())
    }

    @Test
    fun onlyAskedTagsAreWithdrawnWhateverTheServerNames() {
        val asked = listOf("attention-ask-1", "attention-ask-2")
        assertEquals(
            listOf("attention-ask-2"),
            StaleSweep.toWithdraw(asked, listOf("attention-ask-2", "attention-ask-3", "task-4-done", "attention-ask-2")),
        )
    }
}

/** The sweep over the real (shadowed) NotificationManager. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class AndroidNotifierSweepTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val other = NotifyTenant("t2", "b.example.test", 0, legacy = false)
    private lateinit var mine: AndroidNotifier
    private lateinit var theirs: AndroidNotifier
    private val asked = mutableListOf<List<String>>()

    private fun notifier(t: NotifyTenant) = AndroidNotifier(app, t) { tag, _ ->
        PendingIntent.getActivity(app, tag.hashCode(), Intent("test.OPEN"), PendingIntent.FLAG_IMMUTABLE)
    }

    private fun showing() = shadowOf(nm).activeNotifications.map { it.tag }.toSet()

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        mine = notifier(other)
        theirs = notifier(LEGACY)
        mine.show(PayloadV2("attention", "1", "attention-ask-1", "Agent ada", "Open?", "/attention"))
        mine.show(PayloadV2("attention", "2", "attention-ask-2", "Agent ada", "Settled?", "/attention"))
        mine.show(PayloadV2("review", "4", "task-4", "Agent ada", "Task 4", "/tasks/4"))
        // Another server's notification under the SAME server tag.
        theirs.show(PayloadV2("attention", "2", "attention-ask-2", "Agent bo", "Theirs", "/attention"))
    }

    @Test
    fun exactlyTheNamedNotificationsOfThisTenantAreWithdrawn() {
        val gone = mine.sweepStale { tags -> asked += tags; listOf("attention-ask-2", "attention-ask-9", "task-4") }
        // The system lists active notifications in no promised order.
        assertEquals(1, asked.size)
        assertEquals(setOf("attention-ask-1", "attention-ask-2"), asked.single().toSet())
        assertEquals(2, asked.single().size)
        assertEquals(listOf("attention-ask-2"), gone)
        assertEquals(setOf("t2:attention-ask-1", "t2:task-4", "default:attention-ask-2"), showing())
    }

    @Test
    fun noAnswerWithdrawsNothing() {
        val before = showing()
        assertEquals(emptyList<String>(), mine.sweepStale { null })
        assertEquals(before, showing())
    }

    @Test
    fun aFailingAskWithdrawsNothing() {
        val before = showing()
        assertEquals(emptyList<String>(), mine.sweepStale { throw java.io.IOException("offline") })
        assertEquals(before, showing())
    }

    @Test
    fun nothingShowingAsksNothing() {
        nm.cancelAll()
        assertTrue(mine.sweepStale { tags -> asked += tags; tags }.isEmpty())
        assertTrue("asked with nothing showing: $asked", asked.isEmpty())
    }
}
