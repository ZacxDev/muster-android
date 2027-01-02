package dev.zacx.muster.feature.widget

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.SizeF
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import dev.zacx.muster.core.auth.AesGcmAead
import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.TenantRecord
import dev.zacx.muster.core.auth.TenantRepository
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.auth.TenantsFile
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.net.AskRequest
import dev.zacx.muster.core.net.DeviceApi
import dev.zacx.muster.feature.stepup.StepUpActivity
import dev.zacx.muster.feature.stepup.StepUpHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val SDK = android.os.Build.VERSION.SDK_INT

/** How many quick pairs, and how many sizes, are drawn to find one that is mixed. */
private const val PAIRS = 10

/** The widget's real parts over a made-up server that is never asked anything (no summary is due). */
class WidgetTestApp : Application(), WidgetHost, StepUpHost {
    // The confirmation is only looked at here: nothing is paired, so nothing could be sent.
    override suspend fun stepUpPairing(tenant: String): StepUpHost.Pairing? = null
    override fun showOutcome(tenant: String, tag: String, title: String, path: String?, outcome: AskOutcome, ifShowing: Boolean) = Unit

    /**
     * Done once, in the middle of a drawing: after its layout number was taken,
     * before that is kept. [skip]: how many drawings are let go by first.
     */
    fun whileDrawing(skip: Int, f: () -> Unit) {
        this.skip = skip
        stepIn = f
    }
    @Volatile private var stepIn: (() -> Unit)? = null
    @Volatile private var skip = 0
    private var inside = false

    /** Nothing is waiting for a drawing any more. */
    fun goOn() {
        stepIn = null
        drawings.incrementAndGet()
    }

    /** How many drawings have begun. */
    val drawings = AtomicInteger()

    /** Glance asks for this whenever it builds a layout for the launcher, which makes it the moment for [whileDrawing]. */
    override fun getPackageName(): String {
        if (Looper.myLooper() == Looper.getMainLooper() && !inside && Throwable().stackTrace.any { it.methodName.startsWith("translateComposition") }) {
            // One drawing is built without a pause on this thread, and asks many times.
            inside = true
            Handler(Looper.getMainLooper()).post { inside = false }
            drawings.incrementAndGet()
            val f = stepIn
            if (f != null && skip-- <= 0) {
                stepIn = null
                f()
            }
        }
        return super.getPackageName()
    }

    /** How long the app needs, ms, to find out what a widget shows. */
    @Volatile var slowly = 0L

    private val file = object : TenantsFile {
        val state = MutableStateFlow(Tenants(migrated = true))
        override val data: Flow<Tenants> = state.onEach { delay(slowly) }
        override suspend fun write(t: Tenants) { state.value = t }
    }
    val tenants = TenantRepository(file, { DeviceRecord() }, {})
    val store by lazy { SnapshotStore(File(noBackupFilesDir, "widget"), AesGcmAead.androidKeystore()) }

    /**
     * 🔴 The widget's clock in these tests is set, not the runner's: what is
     * drawn must not depend on the hour of the run. It begins on a Wednesday at
     * 22:38, whose "Wed 10:38 PM" is as wide as a time gets, and goes on from
     * there, far enough from midnight. Every other hour is WidgetContentTest's.
     */
    private val begin = ZonedDateTime.of(2030, 1, 2, 22, 38, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val started = SystemClock.elapsedRealtime()
    fun now(): Long = begin + SystemClock.elapsedRealtime() - started

    override val widgets by lazy {
        WidgetCenter(
            this, tenants, store, WidgetBindings(this),
            // Nothing is read in this test: a read that begins never ends, so it cannot replace the summary drawn here.
            api = { while (true) Thread.sleep(60_000); @Suppress("UNREACHABLE_CODE") DeviceApi(it) },
            readConfig = { error("not in this test") }, onRevoked = {}, advertise = {},
            open = { _, path -> Intent(Intent.ACTION_VIEW).setPackage(packageName).putExtra("path", path) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default), clock = ::now,
        )
    }

    fun show(rec: DeviceRecord?, servers: Int = 1) {
        val all = listOfNotNull(
            rec?.let { TenantRecord("t1", "muster.example.test", 0, "Default", it) },
            TenantRecord("t2", "work.example.test", 0, "tenant-t2", DeviceRecord(origin = "https://work.example.test")).takeIf { servers > 1 },
        )
        file.state.value = Tenants(all.firstOrNull()?.id, all, true)
    }
}

class WidgetTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, WidgetTestApp::class.java.name, context)
}

/** A home screen of one widget. */
class HomeScreenActivity : Activity() {
    lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(96, 125, 139)) }
        setContentView(root)
    }
}

/**
 * The widget as a launcher shows it: bound to a real AppWidgetHost, drawn by
 * Glance into real RemoteViews, laid out at the sizes a home screen gives it.
 * Every picture is saved (the CI job's artifact), and every one is checked:
 * no text and no button may reach outside the widget or be cut in its height.
 *
 * Light or dark, the font size and the direction of writing are the PHONE's
 * settings: the CI job sets them and runs this once for each, naming the run
 * with `-e look <name>`.
 */
@RunWith(AndroidJUnit4::class)
class WidgetScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WidgetTestApp
    private val look = InstrumentationRegistry.getArguments().getString("look") ?: "light"
    private val out = File(app.filesDir, "widget/$look").apply { mkdirs() }

    /** What a home screen gives the sizes without tabs: Pixel cells (73n-16 x 118m-16 dp), landscape, and a launcher that keeps a margin of its own. */
    private val small = linkedMapOf(
        "2x1" to (130 to 102), "2x2" to (130 to 220), "4x1" to (276 to 102), "landscape-4x1" to (380 to 52),
        "2x2-narrow" to (114 to 204), "4x1-narrow" to (244 to 86),
    )

    /** And those with tabs. The s21 ones are what One UI gives on a Galaxy S21 (360 x 800 dp, a grid of 4 x 6). */
    private val tabbed = linkedMapOf(
        "s21-4x3" to (375 to 323), "s21-4x2" to (375 to 208), "s21-4x4" to (375 to 439),
        "4x2" to (276 to 220), "4x2-low" to (260 to 170), "4x2-narrow" to (244 to 204), "4x3" to (276 to 338), "4x4" to (276 to 456), "4x5" to (276 to 574), "tablet" to (560 to 400),
    )

    /** Every size for the states that fill it; for the others the three of the phone it was made for. */
    private fun sizesOf(state: String, tab: WidgetTab): Map<String, Pair<Int, Int>> {
        val withTabs = if (state in setOf("ready", "many", "two-servers")) tabbed else tabbed.filterKeys { it.startsWith("s21-") }
        return if (tab == WidgetTab.OVERVIEW) small + withTabs else withTabs
    }

    /** muster is dark only: a light phone is looked at to see that nothing changes. Writing from the right changes sides, not states. */
    private fun looked(state: String) = when (look) {
        "light" -> state in setOf("ready", "clear")
        "rtl" -> state in setOf("ready", "reason", "two-servers", "many", "old", "numbers")
        else -> true
    }

    private val paired = DeviceRecord(
        origin = "https://muster.example.test", token = "mdv_" + "T".repeat(43), deviceId = 7, keyAlias = "k",
        servesState = true, servesActions = true, servesChiefMessage = true,
    )

    private fun ago(min: Int) = Instant.ofEpochMilli(app.now() - min * 60_000L).toString()

    private fun body(
        needs: String = "2",
        decisions: String = """[{"id":"ask:1","who":"Shop redesign","line":"Which header should the new page use?","since":"${ago(12)}","path":"/asks/1",
            "answer":{"ask":1,"options":["Compact","With photo"]}},
            {"id":"ask:2","who":"Invoice export","line":"Approve the plan?","since":"${ago(31)}","path":"/asks/2"}]""",
        partial: Boolean = false,
        work: String = """{"total":7,"items":[
            {"id":"w1","title":"Move the photos to the new store","state":"working","who":"Photo upload fix","since":"${ago(22)}","path":"/tasks/1"},
            {"id":"w2","title":"Compare three hosts","state":"waiting","who":"Research","since":"${ago(50)}","path":"/tasks/2"},
            {"id":"w3","title":"Weekly numbers","state":"queued","who":"Reports","since":"${ago(120)}","path":"/tasks/3"},
            {"id":"w4","title":"Login page","state":"finished","who":"Login page","since":"${ago(180)}","path":"/tasks/4"},
            {"id":"w5","title":"Something newer","state":"dreaming","who":"Research","since":"${ago(200)}","path":"/tasks/5"}]}""",
        pages: String = """{"total":12,"items":[
            {"id":"31","title":"Launch checklist","updated_at":"${ago(5)}","path":"/pages/31/view"},
            {"id":"30","title":"Three hosts compared","updated_at":"${ago(142)}","path":"/pages/30/view"},
            {"id":"29","title":"Photo store: what changes for everybody who uploads","updated_at":"${ago(3200)}","path":"/pages/29/view"}]}""",
        more: String = ""","chief_work":$work,"pages":$pages""",
        detail: String = "summary",
        working: String = "5",
        agents: String = """[{"id":"1","name":"Search speed-up","state":"working","since":"${ago(64)}","path":"/s/1"},
            {"id":"2","name":"Photo upload fix","state":"working","since":"${ago(18)}","path":"/s/2"},
            {"id":"3","name":"Docs refresh","state":"quiet","since":"${ago(125)}","path":"/s/3"},
            {"id":"4","name":"Login page","state":"finished","since":"${ago(40)}","path":"/s/4"}]""",
    ) = """{"v":1,"as_of":"${ago(0)}","detail":"$detail","partial":$partial,"counts":{"needs_you":$needs,"working":$working,"finished":3,"quiet":1},
        "decisions":$decisions,"agents":$agents,"chief":{"unread":1,"path":"/agents/1"}$more}"""

    private fun held(body: String?, ageMin: Int = 0, problem: ReadProblem = ReadProblem.NONE, note: AnswerNote? = null) =
        WidgetSnapshot(device = 7, asked = "chief_work,pages", body = body, etag = "\"e\"", readAt = app.now() - ageMin * 60_000L, problem = problem, note = note)

    private val longAsk = """[{"id":"ask:1","who":"Payment provider migration","since":"${ago(200)}","path":"/asks/1",
        "line":"The old provider stops on Friday. Should I move every customer now, or only the new ones and the rest next week, as you said before?",
        "answer":{"ask":1,"options":["Move everybody now","Only new customers","Wait until next week","Ask me tomorrow"]}}]"""

    private val reasonAsk = """[{"id":"ask:1","who":"Shop redesign","line":"Which header should the new page use?","since":"${ago(12)}","path":"/asks/1",
        "context":"The old header hides the search on small screens, and half of the visitors use one. Both new ones keep it in view; the photo loads a little slower.",
        "answer":{"ask":1,"options":["Compact","With photo"]}},
        {"id":"ask:2","who":"Invoice export","line":"Approve the plan?","since":"${ago(31)}","path":"/asks/2","context":"It touches the billing tables, so I want a yes first."}]"""

    /** The states whose drawing differs, each with the pairing it needs (null: no server at all). */
    private fun states(): Map<String, Pair<DeviceRecord?, WidgetSnapshot?>> = linkedMapOf(
        "ready" to (paired to held(body())),
        "long" to (paired to held(body(needs = "12", decisions = longAsk))),
        "reason" to (paired to held(body(decisions = reasonAsk))),
        // Most questions are answered in muster: a reason that had to be cut, and no options.
        "open" to (
            paired to held(
                body(
                    needs = "1",
                    decisions = """[{"id":"ask:1","who":"Shop redesign","line":"May I go on with the second half?","since":"${ago(12)}","path":"/asks/1",
                        "context":"${"The first half is done and reviewed, and the second one changes the checkout. ".repeat(4).take(240)}… (cut: open it for the rest)"}]""",
                ),
            )
            ),
        "stalled" to (paired to held(body(needs = "4"))),
        "two-servers" to (paired to held(body())),
        "two-servers-clear" to (paired to held(body(needs = "0", decisions = "[]"))),
        "clear" to (paired to held(body(needs = "0", decisions = "[]"))),
        "unknown" to (paired to held(body(needs = "null", decisions = "[]", working = "null", agents = "[]", work = "null", pages = "null", partial = true))),
        "older-server" to (paired to held(body(more = ""))),
        "nothing" to (
            paired to held(
                body(needs = "0", decisions = "[]", working = "0", agents = "[]", work = """{"total":0,"items":[]}""", pages = """{"total":0,"items":[]}""")
                    .replace("\"quiet\":1", "\"quiet\":0").replace("\"unread\":1", "\"unread\":0"),
            )
            ),
        "old" to (paired to held(body(), ageMin = 30 * 60)),
        "unreachable" to (paired to held(body(needs = "0", decisions = "[]"), ageMin = 9, problem = ReadProblem.UNREACHABLE)),
        "numbers" to (paired to held(body(detail = "numbers"))),
        "sending" to (paired to held(body(), note = AnswerNote(1, AnswerNote.State.SENDING, at = app.now()))),
        "failed" to (
            paired to held(body(), note = AnswerNote(1, AnswerNote.State.FAILED, "Not sent: muster could not be reached. Tap the button again.", app.now()))
            ),
        // The most the server may send: it all has to reach the launcher in one piece.
        "many" to (
            paired to held(
                body(
                    needs = "14", working = "20",
                    decisions = (1..10).joinToString(",", "[", "]") { """{"id":"$it","who":"Agent number $it","line":"${"Question $it is as long as it may be ".repeat(4).take(138)}?","since":"${ago(it)}","path":"/asks/$it"}""" },
                    agents = (1..30).joinToString(",", "[", "]") { """{"id":"$it","name":"Agent number $it with a long name","state":"${if (it > 12) "finished" else "working"}","since":"${ago(it * 7)}","path":"/s/$it"}""" },
                    work = (1..30).joinToString(",", """{"total":41,"items":[""", "]}") { """{"id":"$it","title":"Item number $it with a title that is long","state":"${listOf("working", "waiting", "queued")[it % 3]}","who":"Agent number $it","since":"${ago(it * 9)}","path":"/tasks/$it"}""" },
                    pages = (1..30).joinToString(",", """{"total":120,"items":[""", "]}") { """{"id":"$it","title":"Page number $it with a title that is long","updated_at":"${ago(it * 50)}","path":"/pages/$it/view"}""" },
                ),
            )
            ),
        "unpaired" to (paired.unpaired() to null),
        "server-too-old" to (paired to held(null, problem = ReadProblem.SERVER_TOO_OLD)),
        "no-server" to (null to null),
    )

    @Test
    fun everySizeInEveryStateFitsAndIsPhotographed() {
        val manager = AppWidgetManager.getInstance(app)
        val provider = ComponentName(app, MusterWidgetReceiver::class.java)
        // What a launcher holds: leave to place a widget. Read to its end, so that it has taken effect.
        instrumentation.uiAutomation.executeShellCommand("appwidget grantbind --package ${app.packageName} --user 0").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        val problems = mutableListOf<String>()
        var pictures = 0
        var expected = 0
        ActivityScenario.launch(HomeScreenActivity::class.java).use { scenario ->
            lateinit var host: AppWidgetHost
            lateinit var view: AppWidgetHostView
            var id = 0
            lateinit var bindings: WidgetBindings
            scenario.onActivity { a ->
                host = AppWidgetHost(a, 1)
                host.deleteHost()
                id = host.allocateAppWidgetId()
                assertTrue("the widget could not be bound", manager.bindAppWidgetIdIfAllowed(id, provider))
                host.startListening()
                view = host.createView(a, id, manager.getAppWidgetInfo(id))
                view.setPadding(0, 0, 0, 0)
                a.root.addView(view)
                bindings = WidgetBindings(app).also { it.choose(id, "t1") }
            }
            // Placing it makes the app look for something to read. There is no server yet, so nothing is.
            Thread.sleep(3_000)
            for (state in states().keys.filter(::looked)) {
                // Made anew each time: a note and an age are from now, not from when the run began.
                val held = states().getValue(state)
                // At a size where every state looks different.
                size(scenario, view, tabbed.getValue("s21-4x4"))
                settle(scenario, view)
                changed(scenario, view, "$look $state", problems.takeIf { state != "no-server" }) {
                    app.show(held.first, servers = if (state.startsWith("two-servers")) 2 else 1)
                    app.widgets.bindings.showTab(id, WidgetTab.OVERVIEW)
                    app.store.update("t1") { held.second }
                    app.widgets.redrawWidgets()
                }
                for (tab in WidgetTab.entries) {
                    // Without a summary there are no tabs.
                    if (tab != WidgetTab.OVERVIEW && held.second?.body == null) continue
                    if (tab != WidgetTab.OVERVIEW) {
                        size(scenario, view, tabbed.getValue("s21-4x4"))
                        settle(scenario, view)
                        changed(scenario, view, "$look $state $tab", problems) { app.widgets.showTab(id, tab) }
                    }
                    for ((name, dp) in sizesOf(state, tab)) {
                        expected++
                        var at = ""
                        scenario.onActivity { at = words(view) }
                        size(scenario, view, dp)
                        // Before Android 12 the launcher holds one size, and Glance draws the next one after the resize.
                        // Two sizes may draw the same words, so this waits for a change, but not for ever; the first
                        // size comes after a cold start, which takes its time.
                        val until = System.currentTimeMillis() + (if (SDK >= 31) 0 else if (pictures == 0) 20_000 else 1_500)
                        while (System.currentTimeMillis() < until) {
                            Thread.sleep(100)
                            var now = ""
                            scenario.onActivity { now = words(view) }
                            if (now != at) break
                        }
                        // The size reached the app, which plans for it and draws again.
                        val told = System.currentTimeMillis() + 5_000
                        while (bindings.sizes(id).none { kotlin.math.abs(it.width.value - dp.first) < 1.5 && kotlin.math.abs(it.height.value - dp.second) < 1.5 } && System.currentTimeMillis() < told) Thread.sleep(50)
                        if (bindings.sizes(id).none { kotlin.math.abs(it.width.value - dp.first) < 1.5 }) problems += "$look $state $name: the app was not told the size: ${bindings.sizes(id)}"
                        Thread.sleep(600)
                        settle(scenario, view)
                        // Newly installed, the system hears of the app once more and puts its margin back: take it off again.
                        var margin = 0
                        scenario.onActivity { margin = view.paddingLeft }
                        if (margin != 0) {
                            size(scenario, view, dp)
                            Thread.sleep(1_000)
                            settle(scenario, view)
                        }
                        scenario.onActivity { if (view.paddingLeft != 0) problems += "$look $state $name: the test's own margin is back" }
                        val shot = if (name in tabbed && held.second?.body != null) "$state--$name--${tab.ordinal + 1}-${tab.key}" else "$state--$name"
                        pictures++
                        // A new drawing may come between the picture and the look at it, and its texts are not laid out yet
                        // then. So what is wrong has to be wrong twice, with a pause between; the picture is the last one.
                        var wrong = emptyList<String>()
                        for (again in 1..2) {
                            photograph(scenario, view, File(out, "$shot.png"))
                            scenario.onActivity { wrong = cutOff(view) + noTime(view, held.second) }
                            if (wrong.isEmpty()) break
                            Thread.sleep(500)
                            settle(scenario, view)
                        }
                        problems += wrong.map { "$look $shot: $it" }
                    }
                }
            }
            scenario.onActivity { host.deleteHost() }
        }
        File(out, "problems.txt").writeText(problems.joinToString("\n"))
        assertEquals("one picture of each size in each state on each tab", expected, pictures)
        assertTrue("cut off:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    /** Does [change] and waits until something else is drawn: the picture of what was there before must not be taken for the new one's. */
    private fun changed(scenario: ActivityScenario<HomeScreenActivity>, view: AppWidgetHostView, what: String, problems: MutableList<String>?, change: suspend () -> Unit): Long {
        var before = ""
        scenario.onActivity { before = describe(view) }
        val start = System.currentTimeMillis()
        runBlocking { change() }
        var now = before
        while (now == before && System.currentTimeMillis() < start + 15_000) {
            Thread.sleep(30)
            scenario.onActivity { now = describe(view) }
        }
        if (now == before) problems?.add("$what: nothing new was drawn")
        return System.currentTimeMillis() - start
    }

    /**
     * Real taps on real tabs, as the launcher passes them on: the tab opens
     * from what is held, its list from the top, and another widget beside it
     * stays where it was.
     */
    @Test
    fun aTapOnATabOpensItOnThisWidgetAlone() {
        val manager = AppWidgetManager.getInstance(app)
        val provider = ComponentName(app, MusterWidgetReceiver::class.java)
        instrumentation.uiAutomation.executeShellCommand("appwidget grantbind --package ${app.packageName} --user 0").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        val problems = mutableListOf<String>()
        val took = mutableListOf<String>()
        ActivityScenario.launch(HomeScreenActivity::class.java).use { scenario ->
            lateinit var host: AppWidgetHost
            lateinit var view: AppWidgetHostView
            var ids = listOf<Int>()
            val bindings = WidgetBindings(app)
            val held = states().getValue("many")
            app.show(held.first)
            scenario.onActivity { a ->
                host = AppWidgetHost(a, 2)
                host.deleteHost()
                ids = List(2) { host.allocateAppWidgetId().also { id -> assertTrue(manager.bindAppWidgetIdIfAllowed(id, provider)); bindings.choose(id, "t1") } }
                host.startListening()
                view = host.createView(a, ids[0], manager.getAppWidgetInfo(ids[0]))
                a.root.addView(view)
            }
            size(scenario, view, tabbed.getValue("s21-4x3"))
            // What was done for the widgets of the test before is over: until then nothing is held of a server that no widget shows.
            Thread.sleep(3_000)
            runBlocking {
                app.store.update("t1") { held.second }
                app.widgets.redrawWidgets()
            }
            val until = System.currentTimeMillis() + 30_000
            while (spoken(scenario, view).none { it.startsWith("Sessions tab") } && System.currentTimeMillis() < until) Thread.sleep(200)
            settle(scenario, view)
            for (name in listOf("Sessions", "Chief", "Pages", "Asks", "Overview", "Sessions")) {
                spoken(scenario, view).let { said -> if (said.none { it.startsWith("$name tab") }) problems += "no screen reader finds the tab $name: $said" }
                took += name + " " + changed(scenario, view, name, problems) { tap(scenario, view, name) } + " ms"
                settle(scenario, view)
                scenario.onActivity {
                    walk(view) { v ->
                        if (v is AbsListView) {
                            if (v.firstVisiblePosition != 0) problems += "$name opens in the middle of its list: ${v.firstVisiblePosition}"
                            // Left scrolled down, for the next one to start at its top all the same.
                            v.setSelection(12)
                        }
                    }
                }
                Thread.sleep(300)
                assertEquals(name.lowercase(), bindings.tab(ids[0]).key)
                assertEquals("the widget beside it", WidgetTab.OVERVIEW, bindings.tab(ids[1]))
            }
            // What a launcher opens when the widget is placed.
            app.startActivity(
                Intent(app, WidgetConfigActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, ids[0]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            Thread.sleep(4_000)
            File(out, "config.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            Thread.sleep(1_000)
            scenario.onActivity { host.deleteHost() }
        }
        File(out, "tab-times.txt").writeText(took.joinToString("\n"))
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /**
     * 🔴 What is on the screen is ONE drawing. Two that follow each other
     * closely can get the same layout number from Glance, and the launcher then
     * writes the later one's words into the places of the earlier one: a count
     * stood where the time belongs, and the time was gone. So drawings that
     * differ are made in quick succession here, at ever other distances, and
     * each is held against the same one made in peace.
     *
     * Only at the largest text: there the plans of one size differ enough to
     * show it (on Android 11; on 15 it was never seen), and it takes minutes.
     */
    @Test
    fun whatIsOnTheScreenIsOneDrawing() {
        assumeTrue(look == "largest")
        val manager = AppWidgetManager.getInstance(app)
        val provider = ComponentName(app, MusterWidgetReceiver::class.java)
        instrumentation.uiAutomation.executeShellCommand("appwidget grantbind --package ${app.packageName} --user 0").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        val mixed = mutableListOf<String>()
        ActivityScenario.launch(HomeScreenActivity::class.java).use { scenario ->
            lateinit var host: AppWidgetHost
            lateinit var view: AppWidgetHostView
            var id = 0
            app.show(paired)
            scenario.onActivity { a ->
                host = AppWidgetHost(a, 3)
                host.deleteHost()
                id = host.allocateAppWidgetId()
                assertTrue(manager.bindAppWidgetIdIfAllowed(id, provider))
                WidgetBindings(app).choose(id, "t1")
                host.startListening()
                view = host.createView(a, id, manager.getAppWidgetInfo(id))
                a.root.addView(view)
            }
            val big = tabbed.getValue("s21-4x4")
            size(scenario, view, big)
            Thread.sleep(3_000)
            fun hold(state: String) = runBlocking {
                app.store.update("t1") { states().getValue(state).second }
                app.widgets.redrawWidgets()
            }
            fun now(dp: Pair<Int, Int> = big): String {
                // The host view puts a margin of its own back when the system hears of the app once more: that is no mixed drawing.
                for (again in 1..5) {
                    var margin = 0
                    scenario.onActivity { margin = view.paddingLeft }
                    if (margin == 0) break
                    size(scenario, view, dp)
                    Thread.sleep(1_500)
                    settle(scenario, view)
                }
                var s = ""
                scenario.onActivity { s = places(view) }
                return s
            }
            /** What is there once it is quiet; [want] has to be wrong twice, a second apart, to count. */
            fun check(what: String, want: String, dp: Pair<Int, Int> = big) {
                settle(scenario, view)
                if (now(dp) == want) return
                Thread.sleep(1_000)
                settle(scenario, view)
                val had = now(dp)
                if (had != want) mixed += "$what: '$had' instead of '$want'"
            }

            // What was done for the widgets of the test before may still take away what is held.
            for (again in 1..10) {
                hold("ready")
                Thread.sleep(3_000)
                if ("Launch checklist" in now()) break
            }
            val calm = WidgetTab.entries.associateWith { t ->
                runBlocking { app.widgets.showTab(id, t) }
                Thread.sleep(2_000)
                settle(scenario, view)
                now()
            }
            assertEquals("every tab looks different: $calm", 5, calm.values.toSet().size)
            val tabs = WidgetTab.entries
            // 🔴 By force first: the second change comes while the first drawing is being built.
            for (skip in 0..1) for (one in tabs) for (two in tabs) {
                if (one == two) continue
                runBlocking { app.widgets.showTab(id, tabs.first { it != one && it != two }) }
                Thread.sleep(1_000)
                settle(scenario, view)
                val came = CountDownLatch(1)
                app.whileDrawing(skip) {
                    // The drawing stands still until the change is there, waiting for this very thread.
                    val asked = CountDownLatch(1)
                    CoroutineScope(Dispatchers.Default).launch { app.widgets.showTab(id, two); asked.countDown() }
                    asked.await(3, TimeUnit.SECONDS)
                    Thread.sleep(200)
                    holdStorage()
                    came.countDown()
                }
                runBlocking { app.widgets.showTab(id, one) }
                // Glance may draw once only, and then there is no second one to step into.
                if (!came.await(if (skip == 0) 15 else 2, TimeUnit.SECONDS)) {
                    assertEquals("nothing was drawn to step into", 1, skip)
                    runBlocking { app.widgets.showTab(id, two) }
                }
                app.goOn()
                check("${two.key} while ${one.key} is drawn ($skip)", calm.getValue(two))
            }
            repeat(PAIRS) { i ->
                val (one, two) = tabs[i % 5] to tabs[(i * 3 + 2) % 5]
                // The later one has to come while the earlier one is being drawn, which is at another moment on every machine.
                val gap = i * 37L % 900
                runBlocking { app.widgets.showTab(id, one) }
                Thread.sleep(gap)
                runBlocking { app.widgets.showTab(id, two) }
                check("${one.key}, then ${two.key} after $gap ms", calm.getValue(two))
            }

            // And as it was found: one size after another, where the numbers' lines fit in one plan and not in the other.
            hold("numbers")
            val sizes = listOf("landscape-4x1", "2x2-narrow", "4x1", "2x2", "2x1")
            val still = sizes.associateWith { n ->
                size(scenario, view, small.getValue(n))
                Thread.sleep(3_000)
                settle(scenario, view)
                now(small.getValue(n))
            }
            // 🔴 By force here too: Glance draws the new size, and only then does the app find out what it is.
            for (from in sizes) for (to in sizes) {
                if (from == to) continue
                size(scenario, view, small.getValue(from))
                Thread.sleep(600)
                settle(scenario, view)
                app.slowly = 250
                app.whileDrawing(0) { holdStorage() }
                size(scenario, view, small.getValue(to))
                Thread.sleep(1_200)
                app.goOn()
                app.slowly = 0
                check("$from, then $to slowly", still.getValue(to), small.getValue(to))
            }
            repeat(PAIRS) { i ->
                val n = sizes[i % 5]
                size(scenario, view, small.getValue(n))
                Thread.sleep(400)
                check("resized to $n", still.getValue(n), small.getValue(n))
            }
            scenario.onActivity { host.deleteHost() }
        }
        File(out, "mixed.txt").writeText(mixed.joinToString("\n"))
        assertTrue("${mixed.size} drawings of two:\n" + mixed.joinToString("\n"), mixed.isEmpty())
    }

    /**
     * Everything that waits for the disk waits until the NEXT drawing begins
     * (two seconds at most): the layout number of the one that is being built
     * is not kept before the next change has come.
     */
    private fun holdStorage() {
        val mine = app.drawings.get()
        val end = SystemClock.elapsedRealtime() + 2_000
        repeat(64) {
            CoroutineScope(Dispatchers.IO).launch { while (app.drawings.get() == mine && SystemClock.elapsedRealtime() < end) Thread.sleep(5) }
        }
        Thread.sleep(50)
    }

    /** Every text with the place where it starts, without those of a list, which come when they come, and without how long ago something was. */
    private fun places(host: View): String = buildString {
        val zero = IntArray(2).also(host::getLocationInWindow)
        fun go(x: View) {
            if (x.visibility != View.VISIBLE || x is AbsListView) return
            if (x is TextView && x !is android.widget.Chronometer && x.text.isNotEmpty()) {
                val at = IntArray(2).also(x::getLocationInWindow)
                append(x.text.replace(Regex("\\p{Cf}"), "").replace(Regex("[0-9]+ (min|h|d)\\b"), "_")).append('@').append(at[0] - zero[0] + if (x.layoutDirection == View.LAYOUT_DIRECTION_RTL) x.width else 0).append(',').append(at[1] - zero[1]).append('|')
            }
            if (x is ViewGroup) for (i in 0 until x.childCount) go(x.getChildAt(i))
        }
        go(host)
    }

    /** A finger on the tab [name]: down and up in the middle of its fifth of the row, as far as the system is concerned a real one. */
    private fun tap(scenario: ActivityScenario<HomeScreenActivity>, host: View, name: String) {
        var x = 0f
        var y = 0f
        scenario.onActivity { a ->
            val at = IntArray(2).also(host::getLocationOnScreen)
            val n = WidgetTab.entries.indexOfFirst { it.key == name.lowercase() }
            val nth = if (a.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) 4 - n else n
            x = at[0] + host.width * (nth + 0.5f) / 5
            y = at[1] + 26 * a.resources.displayMetrics.density
        }
        val down = android.os.SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 40)) {
            val e = MotionEvent.obtain(down, at, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            assertTrue("the tap could not be made", instrumentation.uiAutomation.injectInputEvent(e, true))
            e.recycle()
        }
    }

    /** What a screen reader has to say, in the order of the views. */
    private fun spoken(scenario: ActivityScenario<HomeScreenActivity>, host: View): List<String> {
        val out = mutableListOf<String>()
        scenario.onActivity { walk(host) { v -> v.contentDescription?.let { out += it.toString() } } }
        return out
    }

    private fun size(scenario: ActivityScenario<HomeScreenActivity>, view: AppWidgetHostView, dp: Pair<Int, Int>) = scenario.onActivity { a ->
        val d = a.resources.displayMetrics.density
        // The host view puts its own margin back whenever the app is updated; the sizes here are without it.
        view.setPadding(0, 0, 0, 0)
        view.layoutParams = FrameLayout.LayoutParams((dp.first * d).toInt(), (dp.second * d).toInt()).apply { topMargin = (40 * d).toInt(); leftMargin = (8 * d).toInt() }
        // As a launcher does it: the widget's size without any margin, straight into its options.
        AppWidgetManager.getInstance(a).updateAppWidgetOptions(
            view.appWidgetId,
            Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, dp.first)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, dp.first)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, dp.second)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, dp.second)
                if (SDK >= 31) putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(dp.first.toFloat(), dp.second.toFloat())))
            },
        )
    }

    /** Waits until Glance's drawing has arrived and the layout has been quiet for a moment. */
    private fun settle(scenario: ActivityScenario<HomeScreenActivity>, view: AppWidgetHostView) {
        var last = ""
        var same = 0
        val end = System.currentTimeMillis() + 20_000
        while (same < 4 && System.currentTimeMillis() < end) {
            Thread.sleep(120)
            var now = ""
            scenario.onActivity { now = describe(view) }
            if (now == last && now.isNotEmpty() && "Loading" !in now) same++ else same = 0
            last = now
        }
    }

    private fun describe(v: View): String = buildString {
        walk(v) { append(it::class.java.simpleName).append(it.width).append('x').append(it.height); if (it is TextView && it !is android.widget.Chronometer) append(it.text) }
    }

    private fun words(v: View): String = buildString { walk(v) { if (it is TextView && it !is android.widget.Chronometer) append(it.text).append('|') } }

    private fun walk(v: View, f: (View) -> Unit) {
        if (v.visibility != View.VISIBLE) return
        f(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), f)
    }

    /** Texts and buttons that are not wholly there. A list scrolls, so what leaves a list is not cut off. */
    private fun cutOff(host: AppWidgetHostView): List<String> {
        val out = mutableListOf<String>()
        val whole = Rect().also { host.getGlobalVisibleRect(it) }
        fun check(v: View, inList: Boolean) {
            if (v.visibility != View.VISIBLE) return
            // In a list too, a text squeezed to nothing by what stands beside it is gone, wherever the list is scrolled to.
            if (inList && v is TextView && v.text.isNotEmpty() && v.layout != null) {
                val shown = (0 until minOf(v.lineCount, v.maxLines.coerceAtLeast(1))).sumOf { v.layout.getLineEnd(it) - v.layout.getLineStart(it) - v.layout.getEllipsisCount(it) }
                if (v.width == 0 || shown < minOf(4, v.text.length)) out += "'${v.text}' is squeezed out of its row"
            }
            if (!inList && v is TextView && v.text.isNotEmpty()) {
                val at = IntArray(2).also(v::getLocationInWindow)
                val r = Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
                if (r.top < whole.top || r.bottom > whole.bottom || r.left < whole.left || r.right > whole.right) out += "'${v.text}' reaches outside: $r in $whole"
                val seen = Rect()
                if (!v.getGlobalVisibleRect(seen) || seen.height() < v.height) out += "'${v.text}' is hidden or cut: ${seen.height()} of ${v.height}"
                // As many lines as it is allowed: a longer text ends in "…", which is meant.
                val l = v.layout
                val need = l?.getLineTop(minOf(l.lineCount, v.maxLines.coerceAtLeast(1))) ?: 0
                if (need > v.height + 1) out += "'${v.text}' needs $need, has ${v.height}"
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) check(v.getChildAt(i), inList || v is AbsListView)
        }
        check(host, false)
        if (host.childCount == 0) out += "nothing was drawn"
        return out
    }

    /** 🔴 Every picture of something that was read says when, with its day, and whole. */
    private fun noTime(host: AppWidgetHostView, held: WidgetSnapshot?): List<String> {
        if (held?.body == null) return emptyList()
        var found = false
        walk(host) { v ->
            if (v is TextView && v !is android.widget.Chronometer && v.layout != null) {
                val cut = v.layout.getEllipsisCount(minOf(v.lineCount, v.maxLines.coerceAtLeast(1)) - 1) > 0
                if (!cut && Regex("(Mon|Tue|Wed|Thu|Fri|Sat|Sun) [0-9]{1,2}:[0-9]{2}|(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) [0-9]{1,2}").containsMatchIn(v.text)) found = true
            }
        }
        return if (found) emptyList() else listOf("does not say when it is from")
    }

    /**
     * What comes before the fingerprint when the agent gave a reason: all of
     * the longest question, reason and answer there can be, on the screen or
     * within the panel's own scrolling, and no way on before its end was seen.
     */
    @Test
    fun theWholeReasonIsReadableBeforeTheFingerprint() = readThePanel("", mustScroll = false)

    /** The same where it cannot all be on the screen at once, as in half a split screen or on its side: it has to be scrolled. */
    @Test
    fun onALowScreenItHasToBeScrolledFirst() {
        fun sh(c: String) = instrumentation.uiAutomation.executeShellCommand(c).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        val before = String(sh("wm size")).lines().last { it.contains(":") }.substringAfterLast(":").trim()
        try {
            sh("wm size 1080x500")
            Thread.sleep(3_000)
            readThePanel("low-", mustScroll = true)
        } finally {
            sh("wm size $before")
            Thread.sleep(2_000)
        }
    }

    private fun readThePanel(prefix: String, mustScroll: Boolean) {
        val question = ("muster.example.test · " + "Should every customer move to the new provider now, or only the new ones? ".repeat(2)).take(162)
        val reason = "The old provider stops on Friday and answers slowly already. ".repeat(5).take(279) + "."
        val request = AskRequest(ActionId.ASK_ANSWER, "1", "Move everybody to the new one right now")
        val i = StepUpActivity.inAppIntent(app, "t1", "widget-ask:1", question, null, request, reason = reason)
        app.startActivity(i)
        val ui = instrumentation.uiAutomation
        fun all(): List<AccessibilityNodeInfo> {
            val out = mutableListOf<AccessibilityNodeInfo>()
            fun walk(n: AccessibilityNodeInfo?) { n ?: return; out += n; for (k in 0 until n.childCount) walk(n.getChild(k)) }
            walk(ui.rootInActiveWindow)
            return out
        }
        fun go() = all().firstOrNull { it.text?.toString()?.equals("Continue", ignoreCase = true) == true }
        val end = System.currentTimeMillis() + 20_000
        while (go() == null && System.currentTimeMillis() < end) Thread.sleep(200)
        Thread.sleep(500)
        fun shoot(name: String) = File(out, "confirm--$prefix$name.png").outputStream().use { ui.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        shoot("start")
        if (mustScroll) assertTrue("nothing to go on with before the end", !go()!!.isEnabled)
        val seen = mutableSetOf<String>()
        var turns = 0
        while (true) {
            seen += all().mapNotNull { it.text?.toString() }
            val scroll = all().firstOrNull { it.isScrollable } ?: break
            if (go()!!.isEnabled || turns++ > 30) break
            assertTrue(scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
            Thread.sleep(400)
        }
        shoot("end")
        if (mustScroll) assertTrue("it had to be scrolled", turns > 0)
        assertTrue("$seen", seen.containsAll(listOf(question, reason, "Your answer: Move everybody to the new one right now")))
        assertTrue("after its end was seen it goes on", go()!!.isEnabled)
        all().first { it.text?.toString()?.equals("Cancel", ignoreCase = true) == true }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun photograph(scenario: ActivityScenario<HomeScreenActivity>, view: View, file: File) {
        val done = CountDownLatch(1)
        var bitmap: Bitmap? = null
        scenario.onActivity { a ->
            val at = IntArray(2).also(view::getLocationInWindow)
            val b = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            PixelCopy.request(a.window, Rect(at[0], at[1], at[0] + view.width, at[1] + view.height), b, { r ->
                if (r == PixelCopy.SUCCESS) bitmap = b
                done.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        val b = checkNotNull(bitmap) { "no picture of ${file.name}" }
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
