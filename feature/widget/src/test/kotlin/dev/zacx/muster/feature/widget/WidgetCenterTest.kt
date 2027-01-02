package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.testing.TestListenableWorkerBuilder
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.auth.Aead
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/** An application whose widget centre the test makes. */
class CenterApp : android.app.Application(), WidgetHost {
    override lateinit var widgets: WidgetCenter
}

/** When the widget reads, what it keeps and when that goes, against a real HTTP server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CenterApp::class)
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
    private val drawn = CopyOnWriteArrayList<List<Int>>()
    private val jobs = CopyOnWriteArrayList<Long>()
    private val later = CopyOnWriteArrayList<Long>()
    @Volatile private var hold: CompletableDeferred<Unit>? = null
    private val paused = CopyOnWriteArrayList<Long>()
    private val redrawIn = CopyOnWriteArrayList<Long>()
    @Volatile private var sealFails = false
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
        store = SnapshotStore(dir, object : Aead by testAead() {
            private val real = testAead()
            override fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray = if (sealFails) throw java.security.ProviderException("no key") else real.encrypt(plain, aad)
        })
        center = WidgetCenter(
            context, tenants, store, WidgetBindings(context), ::DeviceApi,
            readConfig = { config(it) }, onRevoked = { revoked += it }, advertise = { advertised += it }, open = { _, _ -> Intent() },
            scope = scope, redraw = { drawn += it }, clock = now::get, ticks = ticks::incrementAndGet, pauseFor = { paused += it; hold?.await(); ticks.addAndGet(it) }, boot = { 4 },
            work = object : WidgetWork(context) {
                override fun readSoon(tenant: String, askedAt: Long) { asked += tenant; jobs += askedAt }
                override fun readLater(tenant: String, inMs: Long) { later += inMs }
                override fun redrawWhenOld(inMs: Long) { redrawIn += inMs }
            },
        )
        (context as CenterApp).widgets = center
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

    /**
     * 🔴 A phone that was offline gets every signal it missed at once. 120 of
     * them cost one job and one read; those that come while it reads cost one
     * more, ten seconds later, which begins after the last of them.
     */
    @Test
    fun aHundredAndTwentySignalsAtOnceCostOneReadAndTheLastIsAnswered() = runBlocking {
        placed()
        val all = tenants.read()
        coroutineScope { repeat(120) { launch(Dispatchers.IO) { center.onPush("t1", all) } } }
        assertEquals(1, jobs.size)
        val gate = CompletableDeferred<Unit>()
        answer = { runBlocking { gate.await() }; fresh() }
        val first = async(Dispatchers.IO) { center.readForPush("t1", jobs[0]) }
        while (seen.isEmpty()) Thread.sleep(5)
        repeat(120) { center.onPush("t1", all) }
        assertEquals("one more job, not 120", 2, jobs.size)
        gate.complete(Unit)
        assertEquals(WidgetCenter.Outcome.FRESH, first.await())
        val began = ticks.get()
        answer = { MockResponse.Builder().code(304).build() }
        assertEquals("the last signal is answered", WidgetCenter.Outcome.UNCHANGED, center.readForPush("t1", jobs[1]))
        assertEquals(2, seen.size)
        assertTrue("ten seconds apart: $paused", paused.sum() in 9_000L..10_000L && ticks.get() - began > 9_000)
        // The next one starts over; one that a read since has answered costs nothing.
        center.onPush("t1", all)
        center.refresh("t1")
        assertEquals(3, seen.size)
        assertEquals(WidgetCenter.Outcome.COVERED, center.readForPush("t1", jobs[2]))
        assertEquals(3, seen.size)
    }

    /**
     * 🔴 Android stops a job in the middle of its ten seconds, and runs it again
     * later. From then on a push must get a job of its own again, or the last
     * change is not read until the 15 minute job.
     */
    @Test
    fun aJobStoppedInItsWaitDoesNotSwallowThePushesAfterIt() = runBlocking {
        placed()
        val all = tenants.read()
        center.refresh("t1")
        center.onPush("t1", all)
        assertEquals(1, jobs.size)
        fun worker(attempt: Int) = TestListenableWorkerBuilder<WidgetReadWorker>(
            context, Data.Builder().putString(WidgetWork.TENANT, "t1").putLong(WidgetWork.ASKED_AT, jobs[0]).build(), runAttemptCount = attempt,
        ).build()
        hold = CompletableDeferred()
        val first = launch(Dispatchers.Default) { worker(0).doWork() }
        while (paused.isEmpty()) Thread.sleep(5)
        first.cancelAndJoin()
        assertEquals("it never got to read", 1, seen.size)
        hold = null
        worker(1).doWork()
        assertEquals("the rerun reads", 2, seen.size)
        center.onPush("t1", all)
        assertEquals("and the next push has its job", 2, jobs.size)
    }

    /** The refresh button while muster wants a pause: it says that it will come, and when it came it says so no more. */
    @Test
    fun refreshDuringAPauseSaysThatItWillCome() = runBlocking {
        placed()
        center.refresh("t1")
        answer = { MockResponse.Builder().code(429).addHeader("Retry-After", "45").build() }
        center.refresh("t1")
        assertFalse("nobody asked", center.view(1).soon)
        center.refreshAsked(1)
        val v = center.view(1)
        assertTrue(v.soon && !v.refreshing)
        assertTrue(WidgetWords(context).age(v).startsWith("Updates in a minute · "))
        answer = { fresh() }
        ticks.addAndGet(46_000)
        center.refresh("t1")
        assertFalse(center.view(1).soon)
    }

    /** A task that arrived leaves no draft behind, even when its screen was closed before it was heard of. */
    @Test
    fun aSentTaskIsNoDraftAnyMore() = runBlocking {
        center.drafts["t1"] = "Tidy the docs"
        center.onStep("t1", "chief:x", StepUpStep.Ended(AskOutcome.Failed("Not sent: x")))
        assertEquals("Tidy the docs", center.drafts["t1"])
        center.onStep("t1", "chief:x", StepUpStep.Ended(AskOutcome.Done))
        assertNull(center.drafts["t1"])
    }

    /** Opening the app, the refresh button and an action do not wait for the ten seconds. */
    @Test
    fun whatAPersonAsksForIsReadAtOnce() = runBlocking {
        placed()
        center.refresh("t1")
        center.refreshAsked(1)
        center.onAppOpened()
        settle()
        center.onStep("t1", AnswerKey.of(2164), StepUpStep.Ended(AskOutcome.Done))
        settle()
        assertEquals(4, seen.size)
        assertTrue(paused.isEmpty() && later.isEmpty())
    }

    /** 🔴 429: nothing at all for as long as muster says, what is held stays, and a job reads when it is over. */
    @Test
    fun muchTooManyRequestsMeansWaiting() = runBlocking {
        placed()
        center.refresh("t1")
        answer = { MockResponse.Builder().code(429).addHeader("Retry-After", "45").build() }
        assertEquals(WidgetCenter.Outcome.LATER, center.refresh("t1"))
        assertEquals(45.0, later.last() / 1000.0, 0.1)
        assertFalse("the server answered", center.view(1).unreachable)
        assertEquals(2, center.view(1).summary?.counts?.needsYou)
        answer = { fresh() }
        assertEquals(WidgetCenter.Outcome.LATER, center.refresh("t1"))
        assertEquals(2, seen.size)
        ticks.addAndGet(46_000)
        assertEquals(WidgetCenter.Outcome.FRESH, center.refresh("t1"))
    }

    /** 🔴 However often it is asked, the reads leave most of muster's 60 a minute to the answers. */
    @Test
    fun readsNeverUseUpWhatAnAnswerNeeds() = runBlocking {
        placed()
        repeat(100) { center.refresh("t1") }
        assertEquals(20, seen.size)
        assertTrue(later.isNotEmpty() && later.all { it in 1..60_000 })
        ticks.addAndGet(60_000)
        assertEquals(WidgetCenter.Outcome.FRESH, center.refresh("t1"))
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
        center.refresh("t1")
        // A 404 alone (a proxy, a server just starting): what is held stays.
        answer = { MockResponse.Builder().code(404).build() }
        assertEquals(WidgetCenter.Outcome.FAILED, center.refresh("t1"))
        center.view(1).let {
            assertEquals(WidgetView.State.READY, it.state)
            assertTrue(it.unreachable)
        }
        // It could not say: the same.
        config = { false }
        assertEquals(WidgetCenter.Outcome.FAILED, center.refresh("t1"))
        assertEquals(WidgetView.State.READY, center.view(1).state)
        // Its own config says that it serves no summary: that is a server too old.
        config = { tenants.updateDevice(it) { r -> r.copy(servesState = false) }; true }
        assertEquals(WidgetCenter.Outcome.TOO_OLD, center.refresh("t1"))
        assertEquals(WidgetView.State.SERVER_TOO_OLD, center.view(1).state)
        tenants.updateDevice("t1") { it.copy(servesState = true) }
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

    /** 🔴 The last widget went while the phone was offline: the job goes on telling the server, with nothing placed. */
    @Test
    fun thatNoWidgetIsLeftIsToldAgainUntilItIsHeard() = runBlocking {
        store.update("t1") { WidgetSnapshot(7, body()) }
        center.onPeriodicJob()
        assertEquals(listOf("t1"), advertised)
        assertTrue("nothing is kept either", files().isEmpty())
        assertEquals("and nothing is read", 0, seen.size)
    }

    /** A tap on Refresh that fails is tried once more by itself, and not again; "Updating…" stands until that is over. */
    @Test
    fun aRefreshThatFailsIsTriedOnceMore() = runBlocking {
        placed()
        val left = AtomicInteger(1)
        answer = { if (left.getAndDecrement() > 0) MockResponse.Builder().code(503).build() else fresh() }
        center.refreshAsked(1)
        assertEquals(2, seen.size)
        assertEquals(listOf(WidgetCenter.RETRY_MS), paused)
        assertFalse(center.view(1).unreachable)
        answer = { MockResponse.Builder().code(503).build() }
        center.refreshAsked(1)
        assertEquals("one more, and then it says so", 4, seen.size)
        assertTrue(center.view(1).unreachable && !center.view(1).refreshing)
    }

    /** What the version before this one kept was not asked for these parts. The first good read settles it, an unchanged answer too: then the server is old. */
    @Test
    fun afterAnUpdateOfTheAppTheServerIsNotBlamedBeforeItWasAsked() = runBlocking {
        placed()
        val old = body(work = null, pages = null)
        store.update("t1") { snapshot(old, asked = null) }
        assertEquals(PhoneSummary.Area.NotAsked, center.view(1).summary?.chiefWork)
        answer = { MockResponse.Builder().code(304).build() }
        center.refresh("t1")
        assertEquals(PhoneSummary.Area.NotServed, center.view(1).summary?.chiefWork)
        answer = { fresh() }
        center.refresh("t1")
        assertTrue(center.view(1).summary?.chiefWork is PhoneSummary.Area.Known)
    }

    /** 🔴 A tap on a tab may come from a locked phone: this widget is drawn on it, from what is held, and no server is asked anything. */
    @Test
    fun aTabIsShownFromWhatIsHeldAndNothingElseHappens() = runBlocking {
        place(context, 1, 2)
        listOf(1, 2).forEach { center.bindings.choose(it, "t1") }
        center.refresh("t1")
        val before = center.view(1)
        val requests = seen.size
        drawn.clear()
        jobs.clear()
        center.showTab(1, WidgetTab.CHIEF)
        settle()
        assertEquals(listOf(listOf(1)), drawn)
        assertEquals(before.copy(tab = WidgetTab.CHIEF, now = 0), center.view(1).copy(now = 0))
        assertEquals("the other widget stays where it was", WidgetTab.OVERVIEW, center.view(2).tab)
        assertEquals(requests, seen.size)
        assertTrue(jobs.isEmpty() && later.isEmpty() && advertised.isEmpty())
        // A widget that is not placed is none of ours.
        center.showTab(9, WidgetTab.ASKS)
        assertEquals(1, drawn.size)
        assertEquals(WidgetTab.OVERVIEW, center.bindings.tab(9))
    }

    /** 🔴 No change is handed to the drawing while the one before is being drawn, and what came meanwhile comes once, as it is by then. */
    @Test
    fun changesAreDrawnOneAfterTheOther() = runBlocking {
        placed()
        center.refresh("t1")
        val got = CopyOnWriteArrayList<WidgetTab>()
        hold = CompletableDeferred()
        paused.clear()
        val drawing = launch(Dispatchers.Default) { center.views(1).collect { got += it.tab } }
        suspend fun until(f: () -> Boolean) = withTimeout(10_000) { while (!f()) delay(5) }
        until { paused.isNotEmpty() }
        assertEquals(listOf(WidgetTab.OVERVIEW), got)
        center.showTab(1, WidgetTab.CHIEF)
        center.showTab(1, WidgetTab.ASKS)
        delay(200)
        assertEquals("still being drawn", listOf(WidgetTab.OVERVIEW), got)
        hold!!.complete(Unit)
        until { got.size > 1 }
        assertEquals(listOf(WidgetTab.OVERVIEW, WidgetTab.ASKS), got)
        assertEquals(listOf(WidgetCenter.DRAWING_MS, WidgetCenter.KEEPING_MS), paused.take(2))
        drawing.cancelAndJoin()
    }

    /** After a resize ONE side draws: Glance itself up to Android 12, the app after it. Two at once mix their words up. */
    @Test
    @Config(sdk = [30, 31, 34])
    fun aResizeIsDrawnOnce() = runBlocking {
        placed()
        drawn.clear()
        center.onResized(1)
        assertEquals(if (android.os.Build.VERSION.SDK_INT > 31) listOf(listOf(1)) else emptyList<List<Int>>(), drawn)
    }

    /** The clock was set: the waiting redraw counted by the old one, so it is set again for what is left. */
    @Test
    fun aClockThatWasSetArmsTheRedrawAgain() = runBlocking {
        placed()
        center.refresh("t1")
        assertEquals(listOf(WidgetView.OLD_AFTER_MS), redrawIn)
        now.addAndGet(-3 * 3_600_000)
        ticks.addAndGet(20 * 60_000)
        center.onClockSet()
        assertEquals(15.0, redrawIn[1] / 60_000.0, 0.1)
        ticks.addAndGet(20 * 60_000)
        assertTrue(center.view(1).old)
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

    /**
     * 🔴 The step-up screen calls in the middle of a send. A disk that is full or
     * a Keystore that fails must not take the app (and the send) down, and the
     * widget says what became of the answer all the same.
     */
    @Test
    fun aFailingDiskNeitherCrashesTheSendNorHidesItsEnd() = runBlocking {
        placed()
        center.refresh("t1")
        val crashed = CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashed += e }
        try {
            sealFails = true
            val key = AnswerKey.of(2164)
            center.onStep("t1", key, StepUpStep.Sending)
            settle()
            assertEquals(AnswerNote.State.SENDING, center.view(1).note?.state)
            center.onStep("t1", key, StepUpStep.Ended(AskOutcome.Failed("Not sent: x")))
            settle()
            assertEquals("Not sent: x", center.view(1).note?.message)
            center.onStep("t1", key, StepUpStep.Ended(AskOutcome.Done))
            settle()
            assertEquals(AnswerNote.State.SENT, center.view(1).note?.state)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertEquals(emptyList<Throwable>(), crashed)
    }

    /** What was typed for the chief is kept in this process, and goes with the pairing. */
    @Test
    fun aDraftGoesWithThePairing() = runBlocking {
        center.drafts["t1"] = "half a thought"
        center.forget("t1")
        assertNull(center.drafts["t1"])
    }

    @Test
    fun aCancelledPromptLeavesTheWidgetAsItWas() = runBlocking {
        placed()
        center.refresh("t1")
        val before = center.view(1)
        center.onStep("t1", AnswerKey.of(2164), StepUpStep.Cancelled)
        settle()
        assertEquals(before.copy(now = 0), center.view(1).copy(now = 0))
        assertEquals(1, seen.size)
    }

    @Test
    fun onlyAWidgetsOwnKeyIsAnAnswer() {
        assertEquals(41L, AnswerKey.askOf("widget-ask:41"))
        for (k in listOf("widget-ask:0", "widget-ask:", "widget-ask:41x", "attention-ask-41", "chief:1")) assertNull(k, AnswerKey.askOf(k))
    }
}
