package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.TenantRepository
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.net.DeviceApi
import dev.zacx.muster.feature.stepup.StepUpStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** When the widget reads, what it keeps and when that goes, against a real HTTP server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PlainApp::class)
class WidgetCenterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dir = File(context.noBackupFilesDir, "widget-test")
    private val server = MockWebServer()
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private val now = AtomicLong(NOW)
    private val ticks = AtomicLong(1_000)
    private val inFlight = AtomicInteger()
    private val mostInFlight = AtomicInteger()

    @Volatile private var answer: () -> MockResponse = { fresh() }
    private val advertised = CopyOnWriteArrayList<String>()
    private val revoked = CopyOnWriteArrayList<String>()
    private val asked = CopyOnWriteArrayList<String>()
    private var config: suspend (String) -> Boolean = { true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var file: MemTenants
    private lateinit var tenants: TenantRepository
    private lateinit var store: SnapshotStore
    private lateinit var center: WidgetCenter

    private fun fresh(b: String = body(), etag: String = "\"e1\"") = MockResponse.Builder().code(200).addHeader("ETag", etag).body(b).build()

    private fun origin() = server.url("/").toString().trimEnd('/')

    @Before
    fun setUp() {
        dir.deleteRecursively()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                mostInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
                try { return answer() } finally { inFlight.decrementAndGet() }
            }
        }
        server.start()
        build(device(origin()))
    }

    private fun build(d: DeviceRecord) {
        file = MemTenants(tenants(tenant("t1", d), tenant("t2", device("https://b.example.test", token = null))))
        tenants = repo(file)
        store = SnapshotStore(dir, testAead())
        center = WidgetCenter(
            context, tenants, store, WidgetBindings(context), ::DeviceApi,
            readConfig = { config(it) }, onRevoked = { revoked += it }, advertise = { advertised += it }, open = { _, _ -> Intent() },
            scope = scope, redraw = {}, clock = now::get, ticks = ticks::incrementAndGet,
            work = object : WidgetWork(context) {
                override fun readSoon(tenant: String, askedAt: Long) { asked += tenant }
                override fun redrawWhenOld() {}
            },
        )
    }

    @After
    fun tearDown() {
        scope.coroutineContext.job.cancel()
        server.close()
        dir.deleteRecursively()
    }

    private fun placed() {
        place(context, 1)
        center.bindings.choose(1, "t1")
    }

    private fun settle() = runBlocking { scope.coroutineContext.job.children.forEach { it.join() } }

    /** 🔴 No widget, no request, whatever wakes the app. */
    @Test
    fun withNoWidgetPlacedNothingIsEverRead() = runBlocking {
        assertEquals(WidgetCenter.Outcome.NOT_PLACED, center.refresh("t1"))
        center.refreshAll()
        center.onPeriodicJob()
        center.onAppOpened()
        center.onPaired("t1")
        center.onPush("t1", tenants.read())
        center.onStep("t1", "chief:x", StepUpStep.Ended(AskOutcome.Done))
        settle()
        assertEquals(0, seen.size)
        assertTrue(asked.isEmpty())
        assertFalse(center.isShown("t1"))
        // The control: with one placed, the same call reads.
        placed()
        assertEquals(WidgetCenter.Outcome.FRESH, center.refresh("t1"))
        assertEquals(1, seen.size)
        assertTrue(center.isShown("t1"))
        assertFalse(center.isShown("t2"))
    }

    @Test
    fun aPushReadsOnlyForAServerSomeWidgetShows() = runBlocking {
        placed()
        center.onPush("t2", tenants.read())
        assertTrue(asked.isEmpty())
        center.onPush("t1", tenants.read())
        assertEquals(listOf("t1"), asked)
    }

    /** 🔴 Never two reads of a server at once; what came in while one ran is covered by ONE more. */
    @Test
    fun manySignalsDuringOneReadCostOneMore() = runBlocking {
        placed()
        val gate = CompletableDeferred<Unit>()
        answer = { runBlocking { gate.await() }; fresh() }
        val first = async(Dispatchers.IO) { center.refresh("t1") }
        while (seen.isEmpty()) Thread.sleep(5)
        val more = (1..6).map { ticks.incrementAndGet() }.map { at -> async(Dispatchers.IO) { center.refresh("t1", at) } }
        Thread.sleep(100)
        assertEquals("the others wait", 1, seen.size)
        gate.complete(Unit)
        val outs = listOf(first.await()) + more.awaitAll()
        assertEquals(2, seen.size)
        assertEquals(1, mostInFlight.get())
        assertEquals(5, outs.count { it == WidgetCenter.Outcome.COVERED })
    }

    @Test
    fun anUnchangedSummaryIsConfirmedNotReadAgain() = runBlocking {
        placed()
        center.refresh("t1")
        now.addAndGet(20 * 60_000)
        answer = { MockResponse.Builder().code(304).build() }
        assertEquals(WidgetCenter.Outcome.UNCHANGED, center.refresh("t1"))
        assertNull(seen[0].headers["If-None-Match"])
        assertEquals("\"e1\"", seen[1].headers["If-None-Match"])
        val v = center.view(1)
        assertEquals(now.get(), v.readAt)
        assertEquals(2, v.summary?.counts?.needsYou)
        // As long as the phone holds it, how long a question waited still counts from the first read.
        assertEquals(NOW - 12 * 60_000 - 5_000, v.local(v.top!!.since!!))
    }

    @Test
    fun aFailedReadKeepsWhatIsHeldAndSaysSo() = runBlocking {
        placed()
        answer = { MockResponse.Builder().code(503).build() }
        assertEquals(WidgetCenter.Outcome.FAILED, center.refresh("t1"))
        assertEquals(WidgetView.State.UNREACHABLE, center.view(1).state)
        answer = { fresh(body(needs = "0", decisions = "[]")) }
        center.refresh("t1")
        assertEquals(WidgetView.Headline.Clear, center.view(1).headline)
        for (bad in listOf(MockResponse.Builder().code(500).build(), MockResponse.Builder().code(200).body("<html>").build())) {
            answer = { bad }
            now.addAndGet(60_000)
            assertEquals(WidgetCenter.Outcome.FAILED, center.refresh("t1"))
            val v = center.view(1)
            assertTrue(v.unreachable)
            assertEquals(NOW, v.readAt)
            assertEquals(WidgetView.Headline.WasClear, v.headline)
        }
    }

    @Test
    fun aServerThatDoesNotAdvertiseItIsAskedAgainForWhatItServesNotForTheSummary() = runBlocking {
        build(device(origin(), state = false))
        placed()
        assertEquals(WidgetCenter.Outcome.TOO_OLD, center.refresh("t1"))
        assertEquals(0, seen.size)
        assertEquals(WidgetView.State.SERVER_TOO_OLD, center.view(1).state)
        // It could not even be asked: that is not "too old".
        config = { false }
        assertEquals(WidgetCenter.Outcome.FAILED, center.refresh("t1"))
        // It was updated: noticed at the next read.
        config = { tenants.updateDevice(it) { r -> r.copy(servesState = true) }; true }
        assertEquals(WidgetCenter.Outcome.FRESH, center.refresh("t1"))
        assertEquals(WidgetView.State.READY, center.view(1).state)
    }

    @Test
    fun aMissingRouteAndANewerVersionSayWhichSideIsOld() = runBlocking {
        placed()
        answer = { MockResponse.Builder().code(404).build() }
        center.refresh("t1")
        assertEquals(WidgetView.State.SERVER_TOO_OLD, center.view(1).state)
        answer = { fresh(body(v = 2)) }
        center.refresh("t1")
        assertEquals(WidgetView.State.APP_TOO_OLD, center.view(1).state)
    }

    // --- forgetting -------------------------------------------------------------

    private fun files() = dir.listFiles().orEmpty().toList()

    /** 🔴 Names and questions are never on disk in the clear, and one server's file is not another's. */
    @Test
    fun whatIsKeptIsSealed() = runBlocking {
        placed()
        center.refresh("t1")
        val f = files().single()
        val bytes = String(f.readBytes(), Charsets.ISO_8859_1)
        for (word in listOf("Shop", "header", "Search", "needs_you", "body")) assertFalse(word, word in bytes)
        assertNotNull(SnapshotStore(dir, testAead()).read("t1")?.body)
        f.copyTo(File(dir, "t2.sealed"))
        assertNull(SnapshotStore(dir, testAead()).read("t2"))
    }

    @Test
    fun forgettingDeletesItAndTheWidgetShowsNoneOfIt() = runBlocking {
        placed()
        center.refresh("t1")
        assertEquals(1, files().size)
        tenants.updateDevice("t1") { it.unpaired() }
        center.forget("t1")
        assertTrue(files().isEmpty())
        val v = center.view(1)
        assertEquals(WidgetView.State.UNPAIRED, v.state)
        assertNull(v.summary)
    }

    @Test
    fun aRevocationSeenByTheReadWipesAndForgets() = runBlocking {
        placed()
        center.refresh("t1")
        answer = { MockResponse.Builder().code(401).body("""{"error":"${DeviceApi.DEVICE_TOKEN_REFUSAL}"}""").build() }
        assertEquals(WidgetCenter.Outcome.REVOKED, center.refresh("t1"))
        assertTrue(files().isEmpty())
        assertEquals(listOf("t1"), revoked)
        assertNull(center.view(1).summary)
    }

    /** 🔴 The race: the phone is unpaired while a read is on its way back. Nothing of it is kept. */
    @Test
    fun aReadThatComesBackAfterTheUnpairingIsDropped() = runBlocking {
        placed()
        val gate = CompletableDeferred<Unit>()
        answer = { runBlocking { gate.await() }; fresh() }
        val read = async(Dispatchers.IO) { center.refresh("t1") }
        while (seen.isEmpty()) Thread.sleep(5)
        tenants.updateDevice("t1") { it.unpaired() }
        center.forget("t1")
        gate.complete(Unit)
        read.await()
        assertTrue(files().isEmpty())
        // The same when it was paired again meanwhile, as another device.
        tenants.updateDevice("t1") { device(origin(), id = 8, token = "mdv_" + "U".repeat(43)) }
        assertEquals(WidgetView.State.LOADING, center.view(1).state)
    }

    @Test
    fun nothingIsKeptOfAServerNoWidgetShows() = runBlocking {
        placed()
        center.refresh("t1")
        center.bindings.choose(1, "t2")
        center.onWidgetsChanged(read = false)
        assertTrue(files().isEmpty())
        assertEquals("every paired server hears what this phone can now show", listOf("t1"), advertised)
    }

    // --- acting -------------------------------------------------------------------

    @Test
    fun anAnswerSaysSendingThenWhatBecameOfIt() = runBlocking {
        placed()
        center.refresh("t1")
        val key = AnswerKey.of(2164)
        center.onStep("t1", key, StepUpStep.Sending)
        settle()
        assertEquals(AnswerNote.State.SENDING, center.view(1).note?.state)
        assertEquals("nothing is read before it ended", 1, seen.size)
        center.onStep("t1", key, StepUpStep.Ended(AskOutcome.Failed("Not sent: x")))
        settle()
        assertEquals("Not sent: x", center.view(1).note?.message)
        assertEquals(1, seen.size)
        // Settled: read again, and the next question is there with no note under it.
        answer = { fresh(body(needs = "1", decisions = "[$OTHER]"), "\"e2\"") }
        center.onStep("t1", key, StepUpStep.Ended(AskOutcome.Done))
        settle()
        assertEquals(2, seen.size)
        val v = center.view(1)
        assertEquals("Invoice export", v.top?.who)
        assertNull(v.note)
    }

    @Test
    fun aCancelledPromptLeavesTheWidgetAsItWas() = runBlocking {
        placed()
        center.refresh("t1")
        val before = center.view(1)
        center.onStep("t1", AnswerKey.of(2164), StepUpStep.Cancelled)
        settle()
        assertEquals(before, center.view(1))
        assertEquals(1, seen.size)
    }

    @Test
    fun onlyAWidgetsOwnKeyIsAnAnswer() {
        assertEquals(41L, AnswerKey.askOf("widget-ask:41"))
        for (k in listOf("widget-ask:0", "widget-ask:", "widget-ask:41x", "attention-ask-41", "chief:1")) assertNull(k, AnswerKey.askOf(k))
    }
}
