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
import android.util.SizeF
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private val SDK = android.os.Build.VERSION.SDK_INT

/** The widget's real parts over a made-up server that is never asked anything (no summary is due). */
class WidgetTestApp : Application(), WidgetHost, StepUpHost {
    // The confirmation is only looked at here: nothing is paired, so nothing could be sent.
    override suspend fun stepUpPairing(tenant: String): StepUpHost.Pairing? = null
    override fun showOutcome(tenant: String, tag: String, title: String, path: String?, outcome: AskOutcome, ifShowing: Boolean) = Unit

    private val file = object : TenantsFile {
        val state = MutableStateFlow(Tenants(migrated = true))
        override val data: Flow<Tenants> = state
        override suspend fun write(t: Tenants) { state.value = t }
    }
    val tenants = TenantRepository(file, { DeviceRecord() }, {})
    val store by lazy { SnapshotStore(File(noBackupFilesDir, "widget"), AesGcmAead.androidKeystore()) }

    override val widgets by lazy {
        WidgetCenter(
            this, tenants, store, WidgetBindings(this),
            // Nothing is read in this test: a read that begins never ends, so it cannot replace the summary drawn here.
            api = { while (true) Thread.sleep(60_000); @Suppress("UNREACHABLE_CODE") DeviceApi(it) },
            readConfig = { error("not in this test") }, onRevoked = {}, advertise = {},
            open = { _, path -> Intent(Intent.ACTION_VIEW).setPackage(packageName).putExtra("path", path) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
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

    /** What a home screen gives each size: Pixel cells (73n-16 x 118m-16 dp), a low 4x2, a tablet, and landscape. */
    private val sizes = linkedMapOf(
        "2x1" to (130 to 102), "2x2" to (130 to 220), "4x1" to (276 to 102), "4x2" to (276 to 220), "4x2-low" to (260 to 170),
        "4x3" to (276 to 338), "4x4" to (276 to 456), "4x5" to (276 to 574), "tablet" to (560 to 400), "landscape-4x1" to (380 to 52),
        // A launcher that keeps a margin of its own inside its cells.
        "2x2-narrow" to (114 to 204), "4x1-narrow" to (244 to 86), "4x2-narrow" to (244 to 204),
    )


    private val paired = DeviceRecord(
        origin = "https://muster.example.test", token = "mdv_" + "T".repeat(43), deviceId = 7, keyAlias = "k",
        servesState = true, servesActions = true, servesChiefMessage = true,
    )

    private fun ago(min: Int) = Instant.ofEpochMilli(System.currentTimeMillis() - min * 60_000L).toString()

    private fun body(
        needs: String = "2",
        decisions: String = """[{"id":"ask:1","who":"Shop redesign","line":"Which header should the new page use?","since":"${ago(12)}","path":"/asks/1",
            "answer":{"ask":1,"options":["Compact","With photo"]}},
            {"id":"ask:2","who":"Invoice export","line":"Approve the plan?","since":"${ago(31)}","path":"/asks/2"}]""",
        partial: Boolean = false,
        detail: String = "summary",
        working: String = "5",
        agents: String = """[{"id":"1","name":"Search speed-up","state":"working","since":"${ago(64)}","path":"/s/1"},
            {"id":"2","name":"Photo upload fix","state":"working","since":"${ago(18)}","path":"/s/2"},
            {"id":"3","name":"Docs refresh","state":"quiet","since":"${ago(125)}","path":"/s/3"},
            {"id":"4","name":"Login page","state":"finished","since":"${ago(40)}","path":"/s/4"}]""",
    ) = """{"v":1,"as_of":"${ago(0)}","detail":"$detail","partial":$partial,"counts":{"needs_you":$needs,"working":$working,"finished":3,"quiet":1},
        "decisions":$decisions,"agents":$agents,"chief":{"unread":1,"path":"/agents/1"}}"""

    private fun held(body: String?, ageMin: Int = 0, problem: ReadProblem = ReadProblem.NONE, note: AnswerNote? = null) =
        WidgetSnapshot(device = 7, body = body, etag = "\"e\"", readAt = System.currentTimeMillis() - ageMin * 60_000L, problem = problem, note = note)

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
        "unknown" to (paired to held(body(needs = "null", decisions = "[]", working = "null", partial = true))),
        "old" to (paired to held(body(), ageMin = 30 * 60)),
        "unreachable" to (paired to held(body(needs = "0", decisions = "[]"), ageMin = 9, problem = ReadProblem.UNREACHABLE)),
        "numbers" to (paired to held(body(detail = "numbers"))),
        "sending" to (paired to held(body(), note = AnswerNote(1, AnswerNote.State.SENDING, at = System.currentTimeMillis()))),
        "failed" to (
            paired to held(body(), note = AnswerNote(1, AnswerNote.State.FAILED, "Not sent: muster could not be reached. Tap the button again.", System.currentTimeMillis()))
            ),
        // The most the server may send: it all has to reach the launcher in one piece.
        "many" to (
            paired to held(
                body(
                    needs = "14", working = "20",
                    decisions = (1..10).joinToString(",", "[", "]") { """{"id":"$it","who":"Agent number $it","line":"${"Question $it is as long as it may be ".repeat(4).take(138)}?","since":"${ago(it)}","path":"/asks/$it"}""" },
                    agents = (1..30).joinToString(",", "[", "]") { """{"id":"$it","name":"Agent number $it with a long name","state":"${if (it > 12) "finished" else "working"}","since":"${ago(it * 7)}","path":"/s/$it"}""" },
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
            for (state in states().keys) {
                // Made anew each time: a note and an age are from now, not from when the run began.
                val held = states().getValue(state)
                // At a size where every state looks different.
                size(scenario, view, sizes.getValue("4x4"))
                settle(scenario, view)
                var before = ""
                scenario.onActivity { before = describe(view) }
                app.show(held.first, servers = if (state.startsWith("two-servers")) 2 else 1)
                runBlocking { app.store.update("t1") { held.second } }
                runBlocking { app.widgets.redrawWidgets() }
                // The drawing of the state before must not be taken for this one's.
                val end = System.currentTimeMillis() + 15_000
                var now = before
                while (now == before && System.currentTimeMillis() < end) {
                    Thread.sleep(100)
                    scenario.onActivity { now = describe(view) }
                }
                if (now == before && state != "no-server") problems += "$look $state: nothing new was drawn"
                for ((name, dp) in sizes) {
                    var at = ""
                    scenario.onActivity { at = words(view) }
                    size(scenario, view, dp)
                    // Before Android 12 the launcher holds one size, and Glance draws the next one after the resize.
                    // Two sizes may draw the same words, so this waits for a change, but not for ever; the first
                    // size comes after the 4x4, which always differs, and after a cold start, which takes its time.
                    val until = System.currentTimeMillis() + (if (SDK >= 31) 0 else if (name == sizes.keys.first()) 20_000 else 2_500)
                    while (System.currentTimeMillis() < until) {
                        Thread.sleep(100)
                        var now = ""
                        scenario.onActivity { now = words(view) }
                        if (now != at) break
                    }
                    // The size reached the app, which plans for it and draws again.
                    val told = System.currentTimeMillis() + 5_000
                    while (bindings.sizes(id).none { kotlin.math.abs(it.width.value - dp.first) < 1.5 } && System.currentTimeMillis() < told) Thread.sleep(50)
                    if (bindings.sizes(id).none { kotlin.math.abs(it.width.value - dp.first) < 1.5 }) problems += "$look $state $name: the app was not told the size: ${bindings.sizes(id)}"
                    Thread.sleep(500)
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
                    val shot = File(out, "$state--$name.png")
                    photograph(scenario, view, shot)
                    pictures++
                    scenario.onActivity { problems += (cutOff(view) + noTime(view, held.second)).map { "$look $state $name: $it" } }
                }
            }
            scenario.onActivity { host.deleteHost() }
        }
        File(out, "problems.txt").writeText(problems.joinToString("\n"))
        assertEquals("one picture of each size in each state", states().size * sizes.size, pictures)
        assertTrue("cut off:\n" + problems.joinToString("\n"), problems.isEmpty())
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
