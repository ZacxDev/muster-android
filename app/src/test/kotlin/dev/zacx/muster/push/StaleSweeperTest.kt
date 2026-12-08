package dev.zacx.muster.push

import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.TenantRecord
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.model.PayloadV2
import dev.zacx.muster.core.net.DeviceApi
import dev.zacx.muster.feature.notify.AndroidNotifier
import dev.zacx.muster.feature.notify.NotifyTenant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** When the sweep runs (throttle, paired tenants only) and what a reply comes to. */
class StaleSweeperThrottleTest {
    private val token = "mdv_" + "B".repeat(43)
    private val paired = TenantRecord("t1", "a", 1, "tenant-t1", DeviceRecord(origin = "https://a.example.test", token = token))
    private val other = TenantRecord("t2", "b", 2, "tenant-t2", DeviceRecord(origin = "https://b.example.test", token = token))
    private val unpaired = TenantRecord("t3", "c", 3, "tenant-t3", DeviceRecord(origin = "https://c.example.test"))
    private var clock = 1_000_000L
    private val swept = mutableListOf<String>()

    private fun sweeper(all: List<TenantRecord>, sweep: (TenantRecord) -> Unit = { swept += it.id }) =
        StaleSweeper({ Tenants(all = all, migrated = true) }, sweep, now = { clock }, io = Dispatchers.Unconfined)

    @Test
    fun everyPairedTenantIsSweptOncePerGap() = runBlocking {
        val s = sweeper(listOf(paired, unpaired, other))
        s.onForeground()
        assertEquals(listOf("t1", "t2"), swept)
        clock += StaleSweeper.MIN_GAP_MS - 1
        s.onForeground()
        assertEquals("a resume inside the gap sweeps again", listOf("t1", "t2"), swept)
        clock += 1
        s.onForeground()
        assertEquals(listOf("t1", "t2", "t1", "t2"), swept)
    }

    @Test
    fun oneTenantFailingDoesNotStopTheOthers() = runBlocking {
        val s = sweeper(listOf(paired, other)) { if (it.id == "t1") throw IllegalStateException("boom") else swept += it.id }
        s.onForeground()
        assertEquals(listOf("t2"), swept)
    }
}

/** A refused or failed reply withdraws nothing; a good one withdraws exactly what it names. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StaleSweeperReplyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val token = "mdv_" + "B".repeat(43)
    private val server = MockWebServer()
    private lateinit var api: DeviceApi
    private lateinit var notifier: AndroidNotifier

    @Before
    fun setUp() {
        server.start()
        api = DeviceApi(server.url("/").toString())
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        notifier = AndroidNotifier(app, NotifyTenant("t1", "a.example.test", 0, legacy = false)) { tag, _ ->
            PendingIntent.getActivity(app, tag.hashCode(), Intent("test.OPEN"), PendingIntent.FLAG_IMMUTABLE)
        }
        notifier.show(PayloadV2("attention", "1", "attention-ask-1", "Agent ada", "Open?", "/attention"))
        notifier.show(PayloadV2("attention", "2", "attention-ask-2", "Agent ada", "Settled?", "/attention"))
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun reply(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun showing() = shadowOf(nm).activeNotifications.map { it.tag }.toSet()

    private fun sweep() = notifier.sweepStale { tags -> StaleSweeper.answer(api, token, tags) }

    @Test
    fun aGoodReplyWithdrawsExactlyTheNamedOnes() {
        reply(200, """{"stale":["attention-ask-2"]}""")
        assertEquals(listOf("attention-ask-2"), sweep())
        assertEquals(setOf("t1:attention-ask-1"), showing())
    }

    @Test
    fun aRefusedOrFailedReplyWithdrawsNothing() {
        val all = setOf("t1:attention-ask-1", "t1:attention-ask-2")
        // Each answer names a stale tag, so a sweep that trusted the body
        // regardless of the status would withdraw it.
        for ((code, body) in listOf(
            401 to """{"error":"${DeviceApi.DEVICE_TOKEN_REFUSAL}","stale":["attention-ask-2"]}""",
            401 to """{"stale":["attention-ask-2"]}""",
            403 to """{"stale":["attention-ask-2"]}""",
            404 to """{"stale":["attention-ask-2"]}""",
            500 to """{"stale":["attention-ask-2"]}""",
            503 to """{"stale":["attention-ask-2"]}""",
        )) {
            reply(code, body)
            assertEquals("$code withdrew something", emptyList<String>(), sweep())
            assertEquals("$code changed what shows", all, showing())
        }
    }

    @Test
    fun anUnreachableServerWithdrawsNothing() {
        server.close()
        assertNull(StaleSweeper.answer(api, token, listOf("attention-ask-2")))
        assertEquals(emptyList<String>(), sweep())
        assertEquals(setOf("t1:attention-ask-1", "t1:attention-ask-2"), showing())
    }
}
