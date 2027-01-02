package dev.zacx.muster.feature.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.Emittable
import androidx.glance.EmittableWithChildren
import androidx.glance.EmittableWithText
import androidx.glance.action.Action
import androidx.glance.action.ActionModifier
import androidx.glance.appwidget.action.RunCallbackAction
import androidx.glance.appwidget.action.StartActivityIntentAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.semantics.SemanticsModifier
import androidx.glance.semantics.SemanticsProperties
import androidx.glance.testing.GlanceNodeMatcher
import androidx.glance.testing.unit.MappedNode
import androidx.test.core.app.ApplicationProvider
import dev.zacx.muster.core.model.ActionId
import dev.zacx.muster.feature.stepup.StepUpActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Duration.Companion.seconds

/**
 * Every size in every state, at three font sizes: the tree Glance builds, node
 * by node. How it LOOKS is the emulator job's part (WidgetScreensTest).
 */
@SuppressLint("RestrictedApi")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measuring: what fits is the point here
@Config(sdk = [34], application = PlainApp::class)
class WidgetContentTest {
    private val base: Context = ApplicationProvider.getApplicationContext()
    private val opened = "dev.zacx.muster.test.OPEN"

    private fun open(tenant: String?, path: String?) = Intent(opened).setPackage(base.packageName).putExtra("path", path).putExtra("tenant", tenant)

    private fun scaled(f: Float): Context =
        base.createConfigurationContext(Configuration(base.resources.configuration).apply { fontScale = f })

    private fun nodes(view: WidgetView, size: DpSize, font: Float = 1f, context: Context = scaled(font), tab: WidgetTab? = null): List<Emittable> {
        val v = if (tab == null) view else view.copy(tab = tab)
        val out = mutableListOf<Emittable>()
        runGlanceAppWidgetUnitTest(20.seconds) {
            setContext(context)
            setAppWidgetSize(size)
            provideComposable { WidgetContent(v, RealActions(context, v.tenant, v.server, 1, ::open)) }
            onAllNodes(GlanceNodeMatcher<MappedNode>("every node") { out += it.value.emittable; true }).assertAll(GlanceNodeMatcher("any") { true })
        }
        return out.distinctBy { System.identityHashCode(it) }
    }

    private fun Emittable.action(): Action? {
        var a: Action? = null
        modifier.foldIn(Unit) { _, m -> if (m is ActionModifier) a = m.action }
        return a
    }

    private fun Emittable.sem(key: androidx.glance.semantics.SemanticsPropertyKey<*>): Any? {
        var v: Any? = null
        modifier.foldIn(Unit) { _, m -> if (m is SemanticsModifier) m.configuration.getOrNull(key)?.let { v = it } }
        return v
    }

    private fun Emittable.tag() = sem(SemanticsProperties.TestTag) as? String

    private fun List<Emittable>.texts() = filterIsInstance<EmittableWithText>().map { it.text }

    /** The layouts with tabs, and those without. */
    private val tabbed = WidgetPlan.SIZES.filter { WidgetPlan.shapeOf(it) == WidgetPlan.Shape.TABS }
    private val small = WidgetPlan.SIZES - tabbed.toSet()

    /** Each tab of a layout that has them; for the others the one there is. */
    private fun tabsOf(size: DpSize) = if (size in tabbed) WidgetTab.entries else listOf(WidgetTab.OVERVIEW)

    private fun each(font: List<Float> = listOf(1f, 1.3f, 2f), f: (String, WidgetView, DpSize, List<Emittable>) -> Unit) {
        var seen = 0
        for (scale in font) for ((name, view) in everyState()) for (size in WidgetPlan.SIZES) for (tab in tabsOf(size)) {
            val v = view.copy(tab = tab)
            val n = drawn.getOrPut("$name $size $tab $scale") { nodes(v, size, scale) }
            assertTrue("$name $size $tab drew nothing", n.texts().any { it.isNotBlank() })
            f("$name, ${tab.key} at ${size.width.value}x${size.height.value}, font $scale", v, size, n)
            seen++
        }
        assertEquals(font.size * everyState().size * (small.size + tabbed.size * 5), seen)
    }

    private fun path(e: Emittable): String? = (e.action() as? StartActivityIntentAction)?.intent?.getStringExtra("path")

    private fun paths(n: List<Emittable>) = n.mapNotNull(::path).toSet()

    /** The element tagged [tag] and everything in it. */
    private fun within(n: List<Emittable>, tag: String): List<Emittable> {
        fun all(e: Emittable): List<Emittable> = listOf(e) + ((e as? EmittableWithChildren)?.children?.flatMap(::all) ?: emptyList())
        return n.filter { it.tag() == tag }.flatMap(::all)
    }

    /**
     * 🔴 The security rule of the widget, over everything it can draw: a tap
     * starts one of this app's screens, runs the refresh, which reads, or
     * changes which tab is drawn; and
     * whatever changes something is the step-up screen, which prompts first.
     */
    @Test
    fun noTapEverDoesAnythingButOpenAScreenRefreshOrChangeTheTab() {
        var answers = 0
        each { where, v, _, n ->
            for (e in n) {
                val a = e.action()
                val stepUp = a is StartActivityIntentAction && a.intent.component?.className == StepUpActivity::class.java.name
                assertEquals("$where: an answer is wired to the step-up screen, and nothing else is", e.tag() == Tags.ANSWER, stepUp)
                when {
                    a == null -> Unit
                    stepUp -> {
                        answers++
                        val i = (a as StartActivityIntentAction).intent
                        assertEquals(ActionId.ASK_ANSWER.wire, i.getStringExtra("dev.zacx.muster.stepup.ACTION"))
                        assertTrue(where, i.getStringExtra("dev.zacx.muster.stepup.ANSWER") in v.top!!.answer!!.options)
                        assertEquals("t1", i.getStringExtra("dev.zacx.muster.stepup.TENANT"))
                    }
                    a is StartActivityIntentAction -> assertTrue(
                        "$where: ${a.intent}",
                        a.intent.action == opened || a.intent.component?.className in setOf(NewTaskActivity::class.java.name, WidgetConfigActivity::class.java.name),
                    )
                    a is RunCallbackAction -> assertTrue(where, a.callbackClass == RefreshCallback::class.java || a.callbackClass == TabCallback::class.java)
                    else -> throw AssertionError("$where: a tap of an unknown kind: ${a::class.java.name}")
                }
            }
        }
        assertTrue("the walk saw answer buttons ($answers)", answers > 20)
    }

    /** Two buttons whose intents Android cannot tell apart would share one PendingIntent, and one answer would send the other. */
    @Test
    fun everyAnswerButtonHasItsOwnPendingIntent() {
        each(listOf(1f)) { where, _, _, n ->
            val intents = n.filter { it.tag() == Tags.ANSWER }.map { (it.action() as StartActivityIntentAction).intent }
            for (i in intents.indices) for (j in 0 until i) assertFalse(where, intents[i].filterEquals(intents[j]))
        }
    }

    /** Glance keeps a container's first ten children and says nothing about the rest. */
    @Test
    fun noContainerHasMoreChildrenThanGlanceDraws() {
        var lists = 0
        each { where, _, _, n ->
            n.filterIsInstance<EmittableWithChildren>().forEach { c ->
                if (c::class.java.simpleName == "EmittableLazyColumn") lists++ else assertTrue("$where: ${c.children.size} children", c.children.size <= 10)
            }
        }
        assertTrue(lists > 0)
    }

    /** 🔴 "Nothing needs you" only when the server said so, and just now. The same for an empty tab. */
    @Test
    fun allClearIsOnlyEverTheServersOwnFreshWord() {
        fun drew(vararg said: Int): Set<String> {
            val clear = said.map(base::getString)
            val out = mutableSetOf<String>()
            each(listOf(1f)) { where, _, _, n -> if (n.texts().any { t -> clear.any { it in t } && " on " !in t }) out += where.substringBefore(',') }
            return out
        }
        assertEquals(setOf("clear", "clear-nobody-working", "clear-several-servers"), drew(R.string.widget_clear, R.string.widget_clear_short))
        assertEquals(setOf("areas-empty"), drew(R.string.widget_no_work))
        assertEquals(setOf("areas-empty"), drew(R.string.widget_no_pages))
        assertEquals(setOf("clear-nobody-working"), drew(R.string.widget_no_agents))
        for (t in WidgetTab.entries - WidgetTab.OVERVIEW) assertTrue("$t", nodes(everyState().getValue("areas-empty-old"), WidgetPlan.LIST, tab = t).texts().any { " on Mon " in it || " on Jan " in it })
    }

    /**
     * 🔴 "All clear at 8:32" cut to "All clear…" would be a false all-clear:
     * at every size and font size it is there whole, or not at all.
     */
    @Test
    fun anOldAllClearIsNeverCutToAllClear() {
        var whole = 0
        for (font in listOf(1f, 1.3f, 1.6f, 2f)) for (name in listOf("clear-old", "clear-unreachable")) for (size in WidgetPlan.SIZES) for (tab in tabsOf(size)) {
            for (e in nodes(everyState().getValue(name), size, font, tab = tab).filterIsInstance<EmittableWithText>()) {
                if ("clear" !in e.text.lowercase() && "nothing" !in e.text.lowercase()) continue
                whole++
                val room = size.width.value - when {
                    e.tag() == Tags.HEADLINE && size in tabbed -> 12 + 2 * 48 + 16f
                    size in tabbed && tab == WidgetTab.OVERVIEW -> 2 * 12 + 20 + 12f
                    else -> 24f
                }
                val sp = e.style!!.fontSize!!.value
                assertTrue("$name $size $tab font $font: ${e.text}", AndroidTextFit(scaled(font)).lines(e.text, sp, room, bold = true) <= e.maxLines)
            }
        }
        assertTrue("$whole", whole > 20)
    }

    /** 🔴 A count that is not known is never a 0, in what is shown or in what is spoken. */
    @Test
    fun anUnknownCountIsNeverZero() {
        for (name in listOf("unknown", "all-unknown", "features-off", "clear-old", "clear-unreachable", "areas-unknown", "areas-empty-old", "older-server", "app-just-updated")) {
            val v = everyState().getValue(name)
            // An old 0 stands over its time where there are only numbers; a tab says "nothing" in words, and has to be careful with them.
            for (size in if (name == "areas-empty-old") tabbed else WidgetPlan.SIZES) for (tab in tabsOf(size)) {
                val n = nodes(v, size, tab = tab)
                val said = n.texts() + n.mapNotNull { (it.sem(SemanticsProperties.ContentDescription) as? List<*>)?.joinToString() }
                assertTrue("$name $size $tab: $said", said.none { Regex("(^|[^0-9:.])0($|[^0-9:.])").containsMatchIn(it) })
            }
        }
        // "All clear at 8:32" is a time and no zero; the control: a confirmed nothing is a 0 in the strip.
        assertTrue("0" in nodes(everyState().getValue("clear"), WidgetPlan.STRIP).texts())
    }

    private fun words(font: Float = 1f) = WidgetWords(scaled(font))

    /**
     * 🔴 The time, in EVERY size, state and font size, the certain ones first
     * of all: a widget whose app is stopped goes on saying "0 need you" for
     * days, and the time is all that tells. It is there whole, never cut.
     */
    @Test
    fun everySizeAndStateSaysWhenItIsFrom() {
        var seen = 0
        each { where, v, size, n ->
            if (v.state != WidgetView.State.READY) return@each
            val font = where.substringAfterLast(' ').toFloat()
            val at = words(font).stamp(v.readAt, v.now)
            // The day alone will do where an old time has no more room.
            val said = n.filterIsInstance<EmittableWithText>().filter { at in it.text || (at.length > 11 && ", " in at && it.text.endsWith(at.substringBefore(", "))) }
            assertTrue("$where: no '$at' in ${n.texts()}", said.isNotEmpty())
            val fit = AndroidTextFit(scaled(font))
            val room = size.width.value - if (size in tabbed && n.any { it.tag() == Tags.HEAD }) 12f + 48 * (if (n.any { it.tag() == Tags.NEW_TASK } && within(n, Tags.NEW_TASK).texts().isEmpty()) 2 else 1) else 24f
            assertTrue("$where: '${said.map { it.text }}' is cut", said.any { e ->
                val style = e.style!!
                fit.lines(e.text, style.fontSize!!.value, room, bold = style.fontWeight == androidx.glance.text.FontWeight.Medium) <= e.maxLines
            })
            seen++
        }
        assertTrue("$seen", seen > 2000)
        // Also while it is being read again: the app may be stopped in the middle of that.
        val busy = everyState().getValue("clear").copy(refreshing = true)
        for (size in WidgetPlan.SIZES) assertTrue("$size", nodes(busy, size).texts().any { words().stamp(busy.readAt, busy.now) in it })
    }

    /**
     * 🔴 The time is there whole at every hour of every day, in 12 hours and in
     * 24, just after midnight and when it is yesterday's: also in the
     * narrowest two cells with the largest text, where it is tightest.
     */
    @Test
    fun theTimeFitsAtEveryHour() {
        val zone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        val context = scaled(2f)
        val fit = AndroidTextFit(context)
        var seen = 0
        try {
            val midnight = 1_767_571_200_000L // Monday, 2026-01-05T00:00Z
            for (hours in listOf("12", "24")) {
                android.provider.Settings.System.putString(base.contentResolver, android.provider.Settings.System.TIME_12_24, hours)
                for (day in 0..6) for (min in listOf(0, 1, 9 * 60 + 59, 12 * 60, 12 * 60 + 58, 20 * 60 + 38, 22 * 60 + 58, 23 * 60 + 59)) for (age in listOf(0, 2, 24 * 60)) {
                    val now = midnight + (day * 24 * 60 + min) * 60_000L
                    val read = now - age * 60_000L
                    for (size in listOf(DpSize(114.dp, 204.dp), DpSize(130.dp, 102.dp), DpSize(244.dp, 86.dp), DpSize(375.dp, 208.dp))) {
                        val v = everyState().getValue("numbers-only").copy(now = now, readAt = read, sizes = listOf(size))
                        val e = nodes(v, WidgetPlan.shownIn(size), context = context).first { it.tag() == Tags.AGE } as EmittableWithText
                        val w = WidgetWords(context)
                        val day1 = w.stamp(read, now).substringBefore(", ")
                        assertTrue("$hours h, $now, $age min old at $size: '${e.text}'", w.stamp(read, now) in e.text || (", " in w.stamp(read, now) && e.text.endsWith(day1)))
                        assertTrue("$hours h, $size: '${e.text}' is cut", fit.width(e.text, e.style!!.fontSize!!.value) <= size.width.value - 24)
                        seen++
                    }
                }
            }
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
        assertEquals(2 * 7 * 8 * 3 * 4, seen)
    }

    /**
     * 🔴 The weekday is in the time from the first drawing on, in the language
     * of the words around it and the phone's own choice of 12 or 24 hours:
     * nobody can add it to a widget that is no longer drawn. What is older has
     * its date.
     */
    @Test
    fun theTimeSaysWhichDay() {
        val zone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try {
            fun hours(n: String) = android.provider.Settings.System.putString(base.contentResolver, android.provider.Settings.System.TIME_12_24, n)
            fun said(name: String, w: Int, h: Int, context: Context = base): String {
                val size = DpSize(w.dp, h.dp)
                return (nodes(everyState().getValue(name).copy(sizes = listOf(size)), WidgetPlan.shownIn(size), context = context)
                    .first { it.tag() == Tags.AGE } as EmittableWithText).text.replace('\u202F', ' ')
            }
            fun on(tag: String) = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(tag)) })
            hours("12")
            assertEquals("Updated Mon 2:32 PM", said("clear", 276, 220))
            assertEquals("Mon 2:32 PM", said("clear", 130, 102))
            assertEquals("Mon 2:32 PM", said("clear", 130, 52))
            assertEquals("Updated Mon 2:32 PM", said("clear", 380, 52))
            assertEquals("Updated Jan 4, 8:32 AM", said("old", 276, 220))
            assertEquals("Updated Mon 2:32 PM", said("clear", 375, 439, on("es-CO")))
            hours("24")
            assertEquals("Updated Mon 14:32", said("clear", 276, 220))
            // 🔴 The owner's phone is set to Spanish (Colombia): "Updated vie, 8:18 p. m." was neither language.
            for (tag in listOf("de-DE", "es-CO")) assertEquals(tag, "Updated Mon 14:32", said("clear", 276, 220, on(tag)))
            assertEquals("other digits: the words' own language", "Updated Mon 14:32", said("clear", 276, 220, on("ar-EG")).filter { it != '\u202A' && it != '\u202C' && it != '\u200F' })
            assertTrue(nodes(everyState().getValue("clear-unreachable"), WidgetPlan.CARD, tab = WidgetTab.ASKS).texts().any { it == "Nothing needed you on Mon 14:31" })
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    @Test
    fun timersStandStillWhenNothingIsCertain() {
        val running = { name: String -> nodes(everyState().getValue(name), WidgetPlan.LIST, tab = WidgetTab.SESSIONS).count { it::class.java.simpleName == "EmittableAndroidRemoteViews" } }
        assertEquals(2, running("ready"))
        assertEquals(0, running("old"))
        assertEquals(0, running("unreachable"))
    }

    /** With several servers every size says whose it is, and so does the confirmation. */
    @Test
    fun withSeveralServersItSaysWhich() {
        for (name in listOf("ready-several-servers", "clear-several-servers", "old-several-servers")) for (size in WidgetPlan.SIZES) for (tab in tabsOf(size)) for (font in listOf(1f, 1.3f)) {
            val n = nodes(everyState().getValue(name), size, font, tab = tab)
            val said = n.any { it.tag() == Tags.SERVER && (it as EmittableWithText).text in setOf("a", "a.example.test") } || n.texts().any { it.endsWith(" · a") }
            // The one line at a large font has room for the time or the name; a screen reader gets both.
            if (!(size == WidgetPlan.LINE && font > 1f)) assertTrue("$name $size $tab $font: ${n.texts()}", said)
        }
        // The two never run into each other.
        val foot = nodes(everyState().getValue("ready-several-servers"), WidgetPlan.SMALL)
        assertTrue(foot.any { it.tag() == Tags.SERVER } && "PaddingModifier" in foot.first { it.tag() == Tags.AGE }.modifier.toString())
        val a = nodes(everyState().getValue("ready-several-servers"), WidgetPlan.CARD, tab = WidgetTab.ASKS).first { it.tag() == Tags.ANSWER }.action() as StartActivityIntentAction
        assertEquals("a.example.test · Which header should the new page use?", a.intent.getStringExtra("dev.zacx.muster.stepup.TITLE"))
        assertTrue(nodes(everyState().getValue("ready"), WidgetPlan.CARD).none { it.tag() == Tags.SERVER })
        assertEquals("b.eu", WidgetView.shortLabel("muster.b.eu.test", listOf("muster.a.test", "muster.b.eu.test")))
        assertEquals("a", WidgetView.shortLabel("a", listOf("a", "a")))
    }

    // --- more with more space ------------------------------------------------------

    private fun real(name: String, w: Int, h: Int, font: Float = 1f, tab: WidgetTab = WidgetTab.ASKS): List<Emittable> {
        val size = DpSize(w.dp, h.dp)
        return nodes(everyState().getValue(name).copy(sizes = listOf(size)), WidgetPlan.shownIn(size), font, tab = tab)
    }

    /** The launcher's real size decides, not the breakpoint under it. */
    @Test
    fun theSpaceThatIsThereIsUsed() {
        assertTrue("the time in the low 4x2", real("ready", 260, 190).any { it.tag() == Tags.AGE })
        assertTrue(real("ready", 130, 220).any { it.tag() == Tags.WAITED && (it as EmittableWithText).text == "waiting 12 min" })
        // Every layout is chosen for the size it is planned for, and planned within it.
        for (w in 57..700 step 7) for (h in 40..700 step 9) {
            val r = DpSize(w.dp, h.dp)
            val layout = WidgetPlan.shownIn(r)
            val a = WidgetPlan.actual(layout, listOf(r))
            if (layout.width <= r.width && layout.height <= r.height) assertTrue("$r $a", a.width <= r.width && a.height <= r.height)
            assertEquals("not known: the breakpoint", layout, WidgetPlan.actual(layout, emptyList()))
        }
    }

    @Test
    fun theReasonIsShownWhereThereIsRoomForIt() {
        fun reason(w: Int, h: Int, name: String = "ready-reason") = real(name, w, h).firstOrNull { it.tag() == Tags.CONTEXT } as EmittableWithText?
        for ((w, h) in listOf(276 to 456, 375 to 439, 276 to 574)) {
            val e = reason(w, h)!!
            assertEquals(REASON, e.text)
            assertTrue(e.maxLines >= 2)
        }
        assertNotNull("4x4: as much of a long one as fits", reason(276, 456, "ready-long-reason"))
        // Below 4x4 the whole of it or none.
        for (h in 150..330 step 10) for (name in listOf("ready-reason", "ready-long-reason")) {
            val e = reason(276, h, name) ?: continue
            assertTrue("$name $h", AndroidTextFit(base).lines(e.text, Sizes.SMALL, 240f) <= e.maxLines)
        }
        // The confirmation gets all of it, whatever is drawn here.
        for (name in listOf("ready-reason" to REASON, "ready-long-reason" to "why ".repeat(70).trim())) {
            val a = real(name.first, 276, 574).filter { it.tag() == Tags.ANSWER }.map { (it.action() as StartActivityIntentAction).intent.getStringExtra("dev.zacx.muster.stepup.CONTEXT") }
            for (x in a) assertEquals(name.second, x)
            if (name.first == "ready-reason") assertEquals(2, a.size)
        }
    }

    /** One button stands out at most, and it is the answer when there is one. */
    @Test
    fun atMostOneButtonStandsOut() {
        val accent = androidx.glance.unit.ColorProvider(R.color.widget_on_accent)
        each(listOf(1f)) { where, v, _, n ->
            val main = n.filterIsInstance<EmittableWithText>().filter { it.style?.color == accent && it.tag() != Tags.BADGE }
            assertTrue("$where: ${main.map { it.text }}", main.size <= if (v.uncertain) 0 else 1)
            if (n.any { it.tag() == Tags.ANSWER } && !v.uncertain) assertEquals(where, v.top!!.answer!!.options[0], main.single().text)
        }
        assertEquals("New task", (nodes(everyState().getValue("clear"), WidgetPlan.TALL).filterIsInstance<EmittableWithText>().single { it.style?.color == accent && it.tag() != Tags.BADGE }).text)
    }

    /** A 0 asks for nothing, so it is not in the colour that does. */
    @Test
    fun aZeroIsNotAnAlert() {
        val alert = androidx.glance.unit.ColorProvider(R.color.widget_accent)
        fun colour(name: String, digit: String) = nodes(everyState().getValue(name), WidgetPlan.STRIP).filterIsInstance<EmittableWithText>().first { it.text == digit }.style!!.color
        assertFalse(colour("clear", "0") == alert)
        assertTrue(colour("ready", "2") == alert)
    }

    /** More need you than are listed (a stalled agent): no "1 of 2" that is not so, and a way to the rest. */
    @Test
    fun whatNeedsYouAndIsNotListedIsSaidAndOpensTheList() {
        assertTrue(real("ready", 276, 456).texts().any { it.startsWith("1 of 2") })
        for ((w, h) in listOf(276 to 338, 276 to 456, 375 to 439)) {
            val n = real("more-than-listed", w, h)
            assertTrue("$w x $h", n.texts().none { " of " in it })
            assertTrue("$w x $h: ${n.texts()}", "2 more need you" in n.texts())
            assertEquals(setOf("/attention"), paths(n.filter { it.tag() == Tags.LINK }))
        }
    }

    @Test
    fun theServersOwnListPagesAreUsed() {
        val v = view(snapshot(body(links = """{"needs_you":"/n","working":"/w","finished":"/f","settings":"/s","pages":"/p"}""")))
        assertEquals(setOf("/n", "/w", "/f"), paths(nodes(v, WidgetPlan.STRIP)))
        assertEquals(setOf("/attention", "/agents"), paths(nodes(everyState().getValue("ready"), WidgetPlan.STRIP)))
        val numbers = view(snapshot(body(detail = "numbers", links = """{"settings":"/s"}""")))
        for (t in WidgetTab.entries - WidgetTab.OVERVIEW) assertTrue("$t", "/s" in paths(nodes(numbers, WidgetPlan.LIST, tab = t)))
        // The heading of each tab opens the whole of what it shows a part of.
        fun head(v: WidgetView, t: WidgetTab) = path(nodes(v, WidgetPlan.LIST, tab = t).single { it.tag() == Tags.HEAD })
        assertEquals(listOf("/", "/agents/1", "/w", "/n", "/p"), WidgetTab.entries.map { head(v, it) })
        assertEquals(listOf("/", "/agents/1", "/agents", "/attention", "/pages"), WidgetTab.entries.map { head(everyState().getValue("ready"), it) })
    }

    /**
     * An answer that did not go keeps its buttons where they fit with a shorter
     * word, and nothing says "tap the button again" where there is none.
     */
    @Test
    fun aFailedAnswerKeepsItsButtonsOrDoesNotSpeakOfThem() {
        var short = 0
        val v = everyState().getValue("failed")
        for (font in listOf(1f, 1.3f, 2f)) for (h in 150..460 step 10) {
            val size = DpSize(276.dp, h.dp)
            val n = nodes(v.copy(sizes = listOf(size)), WidgetPlan.shownIn(size), font, tab = WidgetTab.ASKS)
            if (font == 2f && n.none { it.tag() == Tags.QUESTION } && n.none { it.tag() == Tags.NOTE }) continue // a row with room for its name alone
            val note = (n.firstOrNull { it.tag() == Tags.NOTE } as EmittableWithText?)?.text
            assertNotNull("$h $font", note)
            val buttons = n.any { it.tag() == Tags.ANSWER }
            assertEquals("$h $font: $note", buttons, "ap" in note!! && "gain" in note)
            if (buttons && note == "Not sent. Tap again.") short++
            if (font == 1f && h >= 330) assertTrue("$h", buttons)
        }
        assertTrue(short > 0)
    }

    /**
     * Most questions are answered in muster itself (the agent's last words are
     * a chat, which the phone never gets). That is an action with a name, in
     * the place and look of the main one, not a hole where buttons should be.
     */
    @Test
    fun aQuestionToOpenSaysSo() {
        val cut = "${"why ".repeat(60).trim()}… (cut: open it for the rest)"
        val open = """{"id":"ask:9","who":"Shop redesign","line":"May I go on?","since":"2026-01-05T14:20:00Z","path":"/asks/9"}"""
        for (d in listOf(open, open.replace("\"path\"", "\"context\":\"$cut\",\"path\""))) for ((w, h) in listOf(276 to 456, 375 to 439, 560 to 460)) {
            val size = DpSize(w.dp, h.dp)
            val n = nodes(view(snapshot(body(needs = "1", decisions = "[$d]"))).copy(sizes = listOf(size)), WidgetPlan.shownIn(size), tab = WidgetTab.ASKS)
            val b = n.single { it.tag() == Tags.OPEN }
            assertEquals("/asks/9", (b.action() as StartActivityIntentAction).intent.getStringExtra("path"))
            val label = n.filterIsInstance<EmittableWithText>().single { it.text == "Open to answer" }
            assertEquals(androidx.glance.unit.ColorProvider(R.color.widget_on_accent), label.style?.color)
            assertTrue(n.none { it.tag() == Tags.ANSWER })
        }
        // What is no question is only opened.
        assertTrue("Open" in real("many", 276, 456).texts())
    }

    /** English words on a phone set to Arabic: English digits and times, each text marked with its own direction, and no timer in other digits. */
    @Test
    fun numbersAreWrittenInTheLanguageOfTheWords() {
        val arabic = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("ar-EG")) })
        assertEquals("the control: this locale has digits of its own", "\u0661", String.format(java.util.Locale.forLanguageTag("ar-EG"), "%d", 1))
        for (name in listOf("ready", "old", "clear", "more-than-listed")) for (size in WidgetPlan.SIZES) for (tab in tabsOf(size)) {
            val n = nodes(everyState().getValue(name), size, context = arabic, tab = tab)
            assertTrue("$name $size: ${n.texts()}", n.texts().none { t -> t.any { it in '\u0660'..'\u0669' || it in '\u06F0'..'\u06F9' } })
            assertTrue(n.none { it::class.java.simpleName == "EmittableAndroidRemoteViews" })
        }
        val q = nodes(everyState().getValue("ready"), WidgetPlan.CARD, context = arabic, tab = WidgetTab.ASKS).first { it.tag() == Tags.QUESTION } as EmittableWithText
        assertEquals("\u202AWhich header should the new page use?\u202C", q.text.trim('\u200F'))
    }

    /** Several lines of one text are measured together: as so many single lines they come out too tall, and a list too low. */
    @Test
    fun aListKnowsWhereItEndsUnderALongReason() {
        for (font in listOf(1f, 1.3f, 2f)) {
            val fit = AndroidTextFit(scaled(font))
            for (sp in listOf(Sizes.SMALL, Sizes.BODY)) {
                assertEquals(fit.line(sp), fit.block(1, sp))
                for (n in 2..6) assertTrue("$font $sp $n", fit.block(n, sp) < n * fit.line(sp) && fit.block(n, sp) > fit.block(n - 1, sp))
            }
            val size = DpSize(276.dp, 574.dp)
            val v = everyState().getValue("ready-reason").copy(sizes = listOf(size), tab = WidgetTab.ASKS)
            val p = WidgetPlan.of(WidgetPlan.TALL, v, fit, WidgetWords(scaled(font)))
            assertTrue(p.header && p.contextLines > 1 && p.answers.size == 1)
            // Everything that is drawn, from the top edge to the bottom one.
            val card = 10 + fit.line(Sizes.BODY) + 3 + fit.block(p.questionLines, Sizes.BODY) + 3 + fit.block(p.contextLines, Sizes.SMALL) + 6 + WidgetPlan.button(fit) + 10
            assertEquals("font $font", 574 - p.bar - 1 - p.head - 6 - card - 6 - 4, p.list, 3f)
        }
    }

    /** No row of a list is cut in half at its lower edge, and none is stretched when all fit. */
    @Test
    fun theLastRowInViewIsWhole() {
        val rows = List(10) { 48f to true }
        for (h in 60..400) {
            val more = WidgetPlan.stretch(rows, h.toFloat())
            val each = 48 + more
            assertTrue("$h", more >= 0 && kotlin.math.abs(h / each - Math.round(h / each)) < 0.01)
        }
        assertEquals(0f, WidgetPlan.stretch(rows.take(3), 200f))
        // A heading is never the last thing in view: the row before it takes its place.
        assertEquals(22f, WidgetPlan.stretch(listOf(48f to true, 20f to false, 48f to true), 70f))
        // A heading keeps its height, the rows share what is left.
        assertEquals(10f, WidgetPlan.stretch(listOf(20f to false, 48f to true, 48f to true, 48f to true), 136f))
    }

    /** 🔴 Buttons only under a question that is there to read in full, all options or none. */
    @Test
    fun answersNeedTheWholeQuestionAndAllItsOptions() {
        each { where, v, size, n ->
            val shown = n.count { it.tag() == Tags.ANSWER }
            if (shown == 0) return@each
            assertEquals(where, v.top!!.answer!!.options.size, shown)
            val q = n.first { it.tag() == Tags.QUESTION } as EmittableWithText
            assertEquals(where, v.top!!.line, q.text)
            val scale = where.substringAfterLast(' ').toFloat()
            val width = size.width.value - 2 * (8 + 10)
            assertTrue(where, AndroidTextFit(scaled(scale)).lines(q.text, Sizes.BODY, width) <= q.maxLines)
        }
    }

    @Test
    fun whatIsNotAdvertisedOrCannotBeSignedIsNotOffered() {
        each(listOf(1f)) { where, _, _, n ->
            val name = where.substringBefore(',')
            if (name in setOf("read-only-phone", "nothing-advertised")) assertTrue(where, n.none { it.tag() == Tags.ANSWER || it.tag() == Tags.NEW_TASK })
            if (name in setOf("sending", "sent")) assertTrue(where, n.none { it.tag() == Tags.ANSWER })
        }
        val ready = real("ready", 276, 338)
        assertEquals(2, ready.count { it.tag() == Tags.ANSWER })
        for (t in WidgetTab.entries) for (h in listOf(338, 456)) assertEquals("$t $h", 1, real("ready", 276, h, tab = t).count { it.tag() == Tags.NEW_TASK })
        // A failed one may be tried again, with the reason above it.
        val failed = real("failed", 276, 338)
        assertEquals(2, failed.count { it.tag() == Tags.ANSWER })
        assertNotNull(failed.firstOrNull { it.tag() == Tags.NOTE })
    }

    /** Each size answers its own question (the approved design). */
    @Test
    fun eachSizeShowsWhatItIsFor() {
        val v = everyState().getValue("ready")
        val has = { size: DpSize, s: String -> nodes(v, size).texts().any { s in it } }
        val who = "Shop redesign"
        val question = "Which header should the new page use?"
        assertTrue(has(WidgetPlan.LINE, "2 need you"))
        assertTrue(has(WidgetPlan.SMALL, "need you") && !has(WidgetPlan.SMALL, who))
        assertTrue(has(WidgetPlan.SQUARE, who) && has(WidgetPlan.SQUARE, question) && !has(WidgetPlan.SQUARE, "Compact"))
        assertTrue(listOf("2", "5", "3", "working", "finished").all { has(WidgetPlan.STRIP, it) } && !has(WidgetPlan.STRIP, who))
        // Who asks, and that it is one of two: also in the two cells of a Galaxy S21.
        assertTrue(listOf(who, question, "1 of 2", "Compact", "With photo", "Updated").all { x -> real("ready", 375, 208).texts().any { x in it } })
    }

    /** On a phone set to numbers only every tab has its number, no name, and the way to change that. */
    @Test
    fun numbersOnlyShowsNumbersAndWhereToChangeIt() {
        val said = mapOf(WidgetTab.CHIEF to "7 in flight", WidgetTab.SESSIONS to "5 working · 1 quiet", WidgetTab.ASKS to "2 need you", WidgetTab.PAGES to "12 pages")
        for (size in tabbed) for (t in WidgetTab.entries) {
            val n = nodes(everyState().getValue("numbers-only"), size, tab = t)
            val names = listOf("Shop", "Search", "photos", "Launch")
            assertTrue("$size $t: ${n.texts()}", n.texts().none { x -> names.any { it in x } })
            if (t == WidgetTab.OVERVIEW) continue
            assertTrue("$size $t: ${n.texts()}", said.getValue(t) in n.texts())
            assertTrue("/account#devices" in paths(n))
        }
    }

    // --- tabs ------------------------------------------------------------------------

    /** Five tabs at every size from 4x2 up, each at least 48 dp high, each doing nothing but show itself; none below that. */
    @Test
    fun tabsAreThereFromFourByTwoUp() {
        each { where, v, size, n ->
            val tabs = n.filter { it.tag()?.startsWith(Tags.TAB) == true }
            if (size !in tabbed || v.state != WidgetView.State.READY) return@each assertTrue(where, tabs.isEmpty())
            assertEquals(where, WidgetTab.entries.map { Tags.TAB + it.key }, tabs.map { it.tag() })
            for ((e, t) in tabs.zip(WidgetTab.entries)) {
                val a = e.action() as RunCallbackAction
                assertEquals(where, TabCallback::class.java, a.callbackClass)
                assertEquals(where, t.key, a.parameters[TabCallback.TAB])
            }
        }
        for (font in listOf(1f, 1.3f, 2f)) for ((w, h) in listOf(260 to 170, 276 to 220, 375 to 208, 375 to 323, 375 to 439)) {
            val size = DpSize(w.dp, h.dp)
            val p = WidgetPlan.of(WidgetPlan.shownIn(size), everyState().getValue("ready").copy(sizes = listOf(size)), AndroidTextFit(scaled(font)), words(font))
            assertTrue("$font $size", p.bar >= 48 && (p.head == 0f || p.head >= 48) && p.body > 0)
        }
    }

    /** The names and the counts of the tabs on the sizes of a Galaxy S21, and what asks for you in the accent. */
    @Test
    fun eachTabHasItsNameAndItsCount() {
        for (h in listOf(208, 323, 439)) {
            val n = real("ready", 375, h, tab = WidgetTab.OVERVIEW)
            assertEquals(listOf("Overview", "Chief", "7", "Sessions", "6", "Asks", "2", "Pages", "12").sorted(), WidgetTab.entries.flatMap { within(n, Tags.TAB + it.key).texts() }.sorted())
        }
        assertEquals("99+", within(real("many", 375, 323), Tags.TAB + "pages").texts().first { it != "Pages" })
        // No 0, and no mark, where there is nothing to count.
        for (name in listOf("areas-empty", "areas-unknown", "older-server")) assertEquals(name, listOf("Pages"), within(real(name, 375, 323), Tags.TAB + "pages").texts())
    }

    /** One short line for each of the other tabs, and a tap on it goes there, not to the app. */
    @Test
    fun theOverviewLeadsToEveryTab() {
        for ((w, h) in listOf(260 to 170, 276 to 220, 375 to 208, 276 to 338, 375 to 323, 375 to 439)) for (font in listOf(1f, 2f)) {
            val n = real("ready", w, h, font, WidgetTab.OVERVIEW)
            val lines = n.filter { it.tag()?.startsWith(Tags.LINE) == true }
            assertEquals("$w x $h", listOf("asks", "sessions", "chief", "pages").map { Tags.LINE + it }, lines.map { it.tag() })
            for (e in lines) assertEquals(e.tag(), Tags.LINE + (e.action() as RunCallbackAction).parameters[TabCallback.TAB])
            assertTrue("$w x $h: ${n.texts()}", n.texts().containsAll(listOf("2 need you", "5 working", "Launch checklist")) && n.texts().any { it.endsWith("7 in flight") })
        }
    }

    /** Each line says what it is about, and a tab says a thing once: in its heading, or under it. */
    @Test
    fun nothingIsUnnamedAndNothingIsSaidTwice() {
        for (h in listOf(208, 323, 439)) {
            val t = real("ready", 375, h, tab = WidgetTab.OVERVIEW).texts()
            assertTrue("$h: $t", "Chief: 7 in flight" in t && "Latest page · 5 min" in t)
            // The tab counts 6.
            assertTrue("$h: $t", "1 quiet · Search speed-up, Photo upload fix" in t)
            // What is stuck comes before a new message: a line with a count alone looks calm.
            assertTrue("$h: $t", "1 needs a look · 1 new message" in t)
        }
        for (h in listOf(323, 439)) for (name in listOf("clear", "numbers-only", "areas-empty", "clear-nobody-working", "clear-old", "areas-unknown", "older-server")) for (tab in WidgetTab.entries - WidgetTab.OVERVIEW) {
            val t = real(name, 375, h, tab = tab).texts()
            val own = t - WidgetTab.entries.map { words().tab(it) }.toSet()
            val sentences = own.filter { ' ' in it && !Regex("[0-9]+ (min|h|d)").matches(it) } // two things may be as old
            assertEquals("$name $tab $h: $t", sentences.distinct(), sentences)
        }
        assertTrue("Nothing needs you" in real("clear", 375, 323).texts())
        assertTrue("Your chief has nothing in flight." in real("areas-empty", 375, 323, tab = WidgetTab.CHIEF).texts())
    }

    /** 🔴 A server that does not know these parts: its tabs say that it needs an update, and nothing that sounds like "none". */
    @Test
    fun anOlderServerIsNotANothing() {
        for (size in tabbed) for (t in listOf(WidgetTab.CHIEF, WidgetTab.PAGES)) {
            val old = nodes(everyState().getValue("older-server"), size, tab = t).texts()
            assertTrue("$size $t: $old", base.getString(R.string.widget_area_old) in old)
            val unknown = nodes(everyState().getValue("areas-unknown"), size, tab = t).texts()
            assertTrue("$size $t: $unknown", base.getString(R.string.widget_area_unknown) in unknown && base.getString(R.string.widget_area_old) !in unknown)
        }
        // 🔴 Read by 0.5.0, which asked for neither: the app was updated, and its server is not to blame.
        for (size in tabbed) for (t in WidgetTab.entries) {
            val n = nodes(everyState().getValue("app-just-updated"), size, tab = t).texts()
            assertTrue("$size $t: $n", n.none { "server needs an update" in it } && (t !in listOf(WidgetTab.CHIEF, WidgetTab.PAGES) || "This comes with the next update." in n))
        }
        assertTrue(real("older-server", 375, 439, tab = WidgetTab.OVERVIEW).texts().count { it == "server needs an update" } == 2)
        // The rest of an older server's summary is there as ever.
        assertTrue("Search speed-up" in real("older-server", 375, 323, tab = WidgetTab.SESSIONS).texts())
    }

    /** Each row opens exactly its own thing, by the path the server gave it. */
    @Test
    fun everyRowOpensItsOwnThing() {
        fun rows(t: WidgetTab, name: String = "ready", h: Int = 323) = real(name, 375, h, tab = t).filter { it.tag() == Tags.ROW }.map(::path)
        for (h in listOf(208, 323, 439)) {
            assertEquals("working first, then quiet", listOf("/s/1", "/s/2", "/s/3"), rows(WidgetTab.SESSIONS, h = h))
            assertEquals((1..5).map { "/tasks/$it" }, rows(WidgetTab.CHIEF, h = h))
            assertEquals(listOf("/pages/31/view", "/pages/30/view", "/pages/29/view"), rows(WidgetTab.PAGES, h = h))
        }
        assertEquals("the first is on its card", listOf("/asks/2170"), rows(WidgetTab.ASKS))
        // Two cells high with nothing to answer here: one question does not hide the other nine.
        assertEquals((1..10).map { "/asks/$it" }, rows(WidgetTab.ASKS, "many", 208))
        assertEquals(20, rows(WidgetTab.SESSIONS, "many").size)
        assertEquals(MAX_ROWS, rows(WidgetTab.CHIEF, "many").size)
        assertTrue("See all 41" in real("many", 375, 323, tab = WidgetTab.CHIEF).texts())
    }

    /** 🔴 No tap only brings up what the app showed last: each that opens muster names a page. */
    @Test
    fun everyTapThatOpensMusterNamesAPage() {
        var seen = 0
        each(listOf(1f)) { where, v, _, n ->
            if (v.tenant == null) return@each
            for (e in n) {
                val a = e.action() as? StartActivityIntentAction ?: continue
                if (a.intent.action != opened) continue
                seen++
                assertNotNull(where, a.intent.getStringExtra("path"))
            }
        }
        assertTrue("$seen", seen > 1000)
    }

    /** A state this app does not know is an item like the others, and nothing is claimed about it. */
    @Test
    fun anUnknownStateIsStillARow() {
        val t = real("ready", 375, 439, tab = WidgetTab.CHIEF).texts()
        assertTrue("$t", t.containsAll(listOf("Something newer", "Research", "Needs a look · Research", "Working · Photo upload fix", "Queued", "Finished")))
        assertTrue(t.none { "dreaming" in it })
        // Nobody has the third one yet: its state alone, and nothing that separates it from nothing.
        assertTrue("$t", t.none { it.trim().startsWith("·") || it.trim().endsWith("·") })
    }

    /** A name that is the first line of a text with its markup is drawn as a name. */
    @Test
    fun namesAreOneTidyLine() {
        val t = WidgetTab.entries.flatMap { real("raw-names", 375, 439, tab = it).texts() }
        assertTrue("$t", t.containsAll(listOf("Finding (measured today)", "Search speed-up", "Plan b", "Working · quoted", "Notes")))
        assertTrue("$t", t.none { x -> '\n' in x || '#' in x || "**" in x })
    }

    /** What the launcher does not show now is sent with a few rows only: all of it goes in one piece. */
    @Test
    fun onlyTheLayoutThatIsShownHasEveryRow() {
        val v = everyState().getValue("many").copy(sizes = listOf(DpSize(375.dp, 439.dp)), tab = WidgetTab.SESSIONS)
        val rows = tabbed.associateWith { s -> nodes(v, s).count { it.tag() == Tags.ROW } }
        assertEquals(mapOf(WidgetPlan.CARD_LOW to 5, WidgetPlan.CARD to 5, WidgetPlan.LIST to 5, WidgetPlan.TALL to 20), rows)
    }

    /** Every button and every row is at least 48 dp high, whatever the font size. */
    @Test
    fun touchTargetsAreLargeEnough() {
        for (f in listOf(0.85f, 1f, 2f)) {
            val fit = AndroidTextFit(scaled(f))
            assertTrue(WidgetPlan.button(fit) >= 48f)
            for (two in listOf(true, false)) assertTrue(WidgetPlan.row(fit, two) >= 48f)
        }
    }

    private companion object {
        /** What [each] drew: every test that walks over everything looks at the same drawings. */
        val drawn = HashMap<String, List<Emittable>>()
    }
}
