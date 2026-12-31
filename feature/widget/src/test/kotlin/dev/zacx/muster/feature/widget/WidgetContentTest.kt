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

    private fun nodes(v: WidgetView, size: DpSize, font: Float = 1f, context: Context = scaled(font)): List<Emittable> {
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

    private fun each(font: List<Float> = listOf(1f, 1.3f, 2f), f: (String, WidgetView, DpSize, List<Emittable>) -> Unit) {
        var seen = 0
        for (scale in font) for ((name, v) in everyState()) for (size in WidgetPlan.SIZES) {
            val n = nodes(v, size, scale)
            assertTrue("$name $size drew nothing", n.texts().any { it.isNotBlank() })
            f("$name at ${size.width.value}x${size.height.value}, font $scale", v, size, n)
            seen++
        }
        assertEquals(font.size * everyState().size * WidgetPlan.SIZES.size, seen)
    }

    /**
     * 🔴 The security rule of the widget, over everything it can draw: a tap
     * starts one of this app's screens or runs the refresh, which reads; and
     * whatever changes something is the step-up screen, which prompts first.
     */
    @Test
    fun noTapEverDoesAnythingButOpenAScreenOrRefresh() {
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
                    a is RunCallbackAction -> assertEquals(where, RefreshCallback::class.java, a.callbackClass)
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

    /** 🔴 "Nothing needs you" only when the server said so, and just now. */
    @Test
    fun allClearIsOnlyEverTheServersOwnFreshWord() {
        val clear = setOf(base.getString(R.string.widget_clear), base.getString(R.string.widget_clear_short))
        val drew = mutableSetOf<String>()
        for ((name, v) in everyState()) for (size in WidgetPlan.SIZES) {
            if (nodes(v, size).texts().any { t -> clear.any { it in t } && " on " !in t }) drew += name
        }
        assertEquals(setOf("clear", "clear-nobody-working", "clear-several-servers"), drew)
    }

    /**
     * 🔴 "All clear at 8:32" cut to "All clear…" would be a false all-clear:
     * at every size and font size it is there whole, or not at all.
     */
    @Test
    fun anOldAllClearIsNeverCutToAllClear() {
        var whole = 0
        for (font in listOf(1f, 1.3f, 1.6f, 2f)) for (name in listOf("clear-old", "clear-unreachable")) for (size in WidgetPlan.SIZES) {
            val e = nodes(everyState().getValue(name), size, font).firstOrNull { it.tag() == Tags.HEADLINE } as? EmittableWithText ?: continue
            if ("clear" !in e.text.lowercase() && "nothing" !in e.text.lowercase()) continue
            whole++
            val width = if (WidgetPlan.shapeOf(size) == WidgetPlan.Shape.WIDE) (size.width.value - 24 - 12) / 2 else size.width.value - 24
            val sp = e.style!!.fontSize!!.value
            assertTrue("$name $size font $font: ${e.text}", AndroidTextFit(scaled(font)).lines(e.text, sp, width, bold = true) <= e.maxLines)
        }
        assertTrue(whole > 20)
    }

    /** 🔴 A count that is not known is never a 0, in what is shown or in what is spoken. */
    @Test
    fun anUnknownCountIsNeverZero() {
        for (name in listOf("unknown", "all-unknown", "features-off", "clear-old", "clear-unreachable")) {
            val v = everyState().getValue(name)
            for (size in WidgetPlan.SIZES) {
                val n = nodes(v, size)
                val said = n.texts() + n.mapNotNull { (it.sem(SemanticsProperties.ContentDescription) as? List<*>)?.joinToString() }
                assertTrue("$name $size: $said", said.none { Regex("(^|[^0-9:.])0($|[^0-9:.])").containsMatchIn(it) })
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
            val room = if (WidgetPlan.shapeOf(size) == WidgetPlan.Shape.WIDE) (size.width.value - 24 - 12) / 2 else size.width.value - 24
            assertTrue("$where: '${said.map { it.text }}' is cut", said.any { e ->
                val style = e.style!!
                fit.lines(e.text, style.fontSize!!.value, room, bold = style.fontWeight == androidx.glance.text.FontWeight.Bold) <= e.maxLines
            })
            seen++
        }
        assertTrue("$seen", seen > 500)
        // Also while it is being read again: the app may be stopped in the middle of that.
        val busy = everyState().getValue("clear").copy(refreshing = true)
        for (size in WidgetPlan.SIZES) assertTrue("$size", nodes(busy, size).texts().any { words().stamp(busy.readAt, busy.now) in it })
    }

    /**
     * 🔴 The weekday is in the time from the first drawing on, in the phone's
     * language and its own choice of 12 or 24 hours: nobody can add it to a
     * widget that is no longer drawn. What is older has its date.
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
            hours("24")
            assertEquals("Updated Mon 14:32", said("clear", 276, 220))
            assertTrue(said("clear", 276, 220, on("de-DE")), Regex("Updated Mo\\.?,? 14:32").matches(said("clear", 276, 220, on("de-DE"))))
            assertEquals("other digits: the words' own language", "Updated Mon 14:32", said("clear", 276, 220, on("ar-EG")).filter { it != '\u202A' && it != '\u202C' && it != '\u200F' })
            assertTrue(nodes(everyState().getValue("clear-unreachable"), WidgetPlan.CARD).texts().any { it == "Nothing needed you on Mon 14:31" })
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    /** The low 4x2 keeps its counts beside the longer time. */
    @Test
    fun theCountsStayBesideTheTime() {
        val n = real("ready", 260, 170)
        assertTrue("${n.texts()}", "5 working · 3 finished" in n.texts())
    }

    @Test
    fun timersStandStillWhenNothingIsCertain() {
        val running = { name: String -> nodes(everyState().getValue(name), WidgetPlan.LIST).count { it::class.java.simpleName == "EmittableAndroidRemoteViews" } }
        assertEquals(2, running("ready"))
        assertEquals(0, running("old"))
        assertEquals(0, running("unreachable"))
    }

    /** With several servers every size says whose it is, and so does the confirmation. */
    @Test
    fun withSeveralServersItSaysWhich() {
        for (name in listOf("ready-several-servers", "clear-several-servers", "old-several-servers")) for (size in WidgetPlan.SIZES) for (font in listOf(1f, 1.3f)) {
            val n = nodes(everyState().getValue(name), size, font)
            val said = n.any { it.tag() == Tags.SERVER && (it as EmittableWithText).text in setOf("a", "a.example.test") } || n.texts().any { it.endsWith(" · a") }
            // The one line at a large font has room for the time or the name; a screen reader gets both.
            if (!(size == WidgetPlan.LINE && font > 1f)) assertTrue("$name $size $font: ${n.texts()}", said)
        }
        // The two never run into each other.
        val foot = nodes(everyState().getValue("ready-several-servers"), WidgetPlan.SMALL)
        assertTrue(foot.any { it.tag() == Tags.SERVER } && "PaddingModifier" in foot.first { it.tag() == Tags.AGE }.modifier.toString())
        val a = nodes(everyState().getValue("ready-several-servers"), WidgetPlan.CARD).first { it.tag() == Tags.ANSWER }.action() as StartActivityIntentAction
        assertEquals("a.example.test · Which header should the new page use?", a.intent.getStringExtra("dev.zacx.muster.stepup.TITLE"))
        assertTrue(nodes(everyState().getValue("ready"), WidgetPlan.CARD).none { it.tag() == Tags.SERVER })
        assertEquals("b.eu", WidgetView.shortLabel("muster.b.eu.test", listOf("muster.a.test", "muster.b.eu.test")))
        assertEquals("a", WidgetView.shortLabel("a", listOf("a", "a")))
    }

    // --- more with more space ------------------------------------------------------

    private fun real(name: String, w: Int, h: Int, font: Float = 1f): List<Emittable> {
        val size = DpSize(w.dp, h.dp)
        return nodes(everyState().getValue(name).copy(sizes = listOf(size)), WidgetPlan.shownIn(size), font)
    }

    /** Nothing needs you, at 4x2: not one line in an empty card, but who works and who finished last. */
    @Test
    fun aClearCardShowsWhatGoesOn() {
        val t = real("clear", 276, 220).texts()
        for (x in listOf("Nothing needs you", "Search speed-up", "Photo upload fix", "Login page")) assertTrue("$x: $t", x in t)
        assertTrue("$t", t.any { it.startsWith("finished ") })
        // Lower, it says less, and still not nothing.
        assertTrue(real("clear", 260, 170).texts().containsAll(listOf("Nothing needs you", "Search speed-up", "Login page")))
    }

    /** On a phone set to numbers only a card says each number once. */
    @Test
    fun aCardOfNumbersSaysEachOnce() {
        val t = real("numbers-only", 276, 220).texts()
        assertEquals("$t", 1, t.count { "working" in it })
        assertTrue("$t", "5" in t)
    }

    /** With very large text the next question gives up its reason rather than be cut in the middle of a line. */
    @Test
    fun theNextQuestionFitsTheListItIsIn() {
        val both = body(decisions = "[${ask()},${OTHER.dropLast(1)},\"context\":\"$REASON\"}]")
        fun next(font: Float) = DpSize(276.dp, 456.dp).let { nodes(view(snapshot(both)).copy(sizes = listOf(it)), WidgetPlan.shownIn(it), font) }
        assertTrue(REASON in next(1f).texts())
        assertTrue(next(2f).any { it.tag() == Tags.NEXT } && REASON !in next(2f).texts())
    }

    /** The launcher's real size decides, not the breakpoint under it. */
    @Test
    fun theSpaceThatIsThereIsUsed() {
        val low = real("ready", 260, 190)
        assertTrue("the time and the counts in the low 4x2", low.any { it.tag() == Tags.AGE } && low.texts().any { "5 working" in it })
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
        for ((w, h) in listOf(276 to 456, 276 to 574, 560 to 400)) {
            val e = reason(w, h)!!
            assertEquals(REASON, e.text)
            assertTrue(e.maxLines >= 2)
        }
        assertNotNull("4x4: as much of a long one as fits", reason(276, 456, "ready-long-reason"))
        // Below 4x4 the whole of it or none.
        for (h in 150..330 step 10) for (name in listOf("ready-reason", "ready-long-reason")) {
            val e = reason(276, h, name) ?: continue
            assertTrue("$name $h", AndroidTextFit(base).lines(e.text, Sizes.SMALL, 252f) <= e.maxLines)
        }
        // The confirmation gets all of it, whatever is drawn here.
        for (name in listOf("ready-reason" to REASON, "ready-long-reason" to "why ".repeat(70).trim())) {
            val a = real(name.first, 276, 456).filter { it.tag() == Tags.ANSWER }.map { (it.action() as StartActivityIntentAction).intent.getStringExtra("dev.zacx.muster.stepup.CONTEXT") }
            for (x in a) assertEquals(name.second, x)
            if (name.first == "ready-reason") assertEquals(2, a.size)
        }
    }

    /** From 4x4 up the next question is there in its own words, and a tablet's left column goes on with what is done. */
    @Test
    fun largerSizesAddThings() {
        assertTrue(real("ready", 276, 338).none { it.tag() == Tags.NEXT })
        assertEquals("Approve the plan?", (real("ready", 276, 456).first { it.tag() == Tags.NEXT } as EmittableWithText).text)
        assertTrue(real("ready", 276, 456).texts().any { it == "3 finished" })
        val wide = nodes(everyState().getValue("clear"), WidgetPlan.WIDE)
        val lists = wide.filterIsInstance<EmittableWithChildren>().filter { it::class.java.simpleName == "EmittableLazyColumn" }
        fun all(e: Emittable): List<String> = when (e) {
            is EmittableWithText -> listOf(e.text)
            is EmittableWithChildren -> e.children.flatMap(::all)
            else -> emptyList()
        }
        assertEquals(2, lists.size)
        assertTrue("left: ${all(lists[0])}", "Login page" in all(lists[0]))
        assertTrue("right: ${all(lists[1])}", "Search speed-up" in all(lists[1]) && "Login page" !in all(lists[1]))
        // How many of them today, when every one of them is listed.
        val today = view(snapshot(body(finished = "1")))
        assertTrue("1 finished today" in nodes(today, WidgetPlan.LIST).texts())
    }

    /** One button stands out at most, and it is the answer when there is one. */
    @Test
    fun atMostOneButtonStandsOut() {
        val accent = androidx.glance.unit.ColorProvider(R.color.widget_on_accent)
        each(listOf(1f)) { where, v, _, n ->
            val main = n.filterIsInstance<EmittableWithText>().filter { it.style?.color == accent }
            assertTrue("$where: ${main.map { it.text }}", main.size <= if (v.uncertain) 0 else 1)
            if (n.any { it.tag() == Tags.ANSWER } && !v.uncertain) assertEquals(where, v.top!!.answer!!.options[0], main.single().text)
        }
        assertEquals("New task", (nodes(everyState().getValue("clear"), WidgetPlan.LIST).filterIsInstance<EmittableWithText>().single { it.style?.color == accent }).text)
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
        for ((w, h) in listOf(276 to 220, 276 to 338, 276 to 456, 560 to 400)) {
            val n = real("more-than-listed", w, h)
            assertTrue("$w x $h", n.texts().none { " of " in it })
            val more = n.first { (it as? EmittableWithText)?.text == "2 more need you" }
            val row = if (more.action() != null) more else n.filterIsInstance<EmittableWithChildren>().first { more in it.children }
            assertEquals("/attention", (row.action() as StartActivityIntentAction).intent.getStringExtra("path"))
        }
    }

    @Test
    fun theServersOwnListPagesAreUsed() {
        val v = view(snapshot(body(links = """{"needs_you":"/n","working":"/w","finished":"/f","settings":"/s"}""")))
        fun paths(n: List<Emittable>) = n.mapNotNull { (it.action() as? StartActivityIntentAction)?.intent?.getStringExtra("path") }.toSet()
        assertEquals(setOf("/n", "/w", "/f"), paths(nodes(v, WidgetPlan.STRIP)))
        assertEquals(setOf("/attention", "/agents"), paths(nodes(everyState().getValue("ready"), WidgetPlan.STRIP)))
        val numbers = view(snapshot(body(detail = "numbers", links = """{"settings":"/s"}""")))
        assertTrue("/s" in paths(nodes(numbers, WidgetPlan.LIST)))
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
            val n = nodes(v.copy(sizes = listOf(size)), WidgetPlan.shownIn(size), font)
            val note = (n.firstOrNull { it.tag() == Tags.NOTE } as EmittableWithText?)?.text
            assertNotNull("$h $font", note)
            val buttons = n.any { it.tag() == Tags.ANSWER }
            assertEquals("$h $font: $note", buttons, "ap" in note!! && "gain" in note)
            if (buttons && note == "Not sent. Tap again.") short++
            if (font == 1f) assertTrue("$h", buttons)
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
        for (d in listOf(open, open.replace("\"path\"", "\"context\":\"$cut\",\"path\""))) for ((w, h) in listOf(276 to 220, 276 to 456, 560 to 400)) {
            val size = DpSize(w.dp, h.dp)
            val n = nodes(view(snapshot(body(needs = "1", decisions = "[$d]"))).copy(sizes = listOf(size)), WidgetPlan.shownIn(size))
            val b = n.single { it.tag() == Tags.OPEN }
            assertEquals("/asks/9", (b.action() as StartActivityIntentAction).intent.getStringExtra("path"))
            val label = n.filterIsInstance<EmittableWithText>().single { it.text == "Open to answer" }
            assertEquals(androidx.glance.unit.ColorProvider(R.color.widget_on_accent), label.style?.color)
            assertTrue(n.none { it.tag() == Tags.ANSWER })
        }
        // Beside buttons, and for what is no question, it is only "Open".
        assertTrue("Open" in real("ready", 276, 220).texts())
        assertTrue("Open" in real("many", 276, 220).texts())
    }

    /** English words on a phone set to Arabic: English digits and times, each text marked with its own direction, and no timer in other digits. */
    @Test
    fun numbersAreWrittenInTheLanguageOfTheWords() {
        val arabic = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("ar-EG")) })
        assertEquals("the control: this locale has digits of its own", "\u0661", String.format(java.util.Locale.forLanguageTag("ar-EG"), "%d", 1))
        for (name in listOf("ready", "old", "clear", "more-than-listed")) for (size in WidgetPlan.SIZES) {
            val n = nodes(everyState().getValue(name), size, context = arabic)
            assertTrue("$name $size: ${n.texts()}", n.texts().none { t -> t.any { it in '\u0660'..'\u0669' || it in '\u06F0'..'\u06F9' } })
            assertTrue(n.none { it::class.java.simpleName == "EmittableAndroidRemoteViews" })
        }
        val q = nodes(everyState().getValue("ready"), WidgetPlan.CARD, context = arabic).first { it.tag() == Tags.QUESTION } as EmittableWithText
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
            val v = everyState().getValue("ready-reason").copy(sizes = listOf(size))
            val p = WidgetPlan.of(WidgetPlan.TALL, v, fit, WidgetWords(scaled(font)))
            assertTrue(p.header && p.contextLines > 1 && p.answers.size == 1)
            // Everything that is drawn, from the top edge to the bottom one.
            val top = fit.line(Sizes.BODY) + 3 + fit.block(p.questionLines, Sizes.BODY) + 3 + fit.block(p.contextLines, Sizes.SMALL) + 6 + WidgetPlan.button(fit)
            val under = 1 + 4 + fit.line(Sizes.SMALL) + 6 + WidgetPlan.button(fit)
            assertEquals("font $font", 574 - 24 - top - 6 - under, p.list, 3f)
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
            val width = (if (size == WidgetPlan.WIDE) (size.width.value - 24 - 12) / 2 else size.width.value - 24)
            assertTrue(where, AndroidTextFit(scaled(scale)).lines(q.text, Sizes.BODY, width) <= q.maxLines)
        }
    }

    @Test
    fun whatIsNotAdvertisedOrCannotBeSignedIsNotOffered() {
        for (name in listOf("read-only-phone", "nothing-advertised")) for (size in WidgetPlan.SIZES) {
            val n = nodes(everyState().getValue(name), size)
            assertTrue("$name $size", n.none { it.tag() == Tags.ANSWER || it.tag() == Tags.NEW_TASK })
        }
        for (name in listOf("sending", "sent")) for (size in WidgetPlan.SIZES) {
            assertTrue("$name $size", nodes(everyState().getValue(name), size).none { it.tag() == Tags.ANSWER })
        }
        val ready = nodes(everyState().getValue("ready"), WidgetPlan.LIST)
        assertEquals(2, ready.count { it.tag() == Tags.ANSWER })
        assertEquals(1, ready.count { it.tag() == Tags.NEW_TASK })
        // A failed one may be tried again, with the reason above it.
        val failed = nodes(everyState().getValue("failed"), WidgetPlan.LIST)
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
        assertTrue(listOf(who, question, "1 of 2", "Compact", "With photo", "Open", "Updated").all { x -> real("ready", 276, 220).texts().any { x in it } })
        assertTrue(listOf("Compact", "With photo").all { has(WidgetPlan.CARD_LOW, it) })
        for (large in listOf(WidgetPlan.LIST, WidgetPlan.TALL, WidgetPlan.WIDE)) {
            assertTrue(
                "$large",
                listOf(who, question, "Compact", "Invoice export", "Approve the plan?", "Search speed-up", "5 working", "Docs refresh", "3 finished", "Login page", "Chief", "New task")
                    .all { has(large, it) },
            )
        }
    }

    /** With several servers, a widget that has nothing to show yet still says whose it is. */
    @Test
    fun numbersOnlyShowsNumbersAndWhereToChangeIt() {
        val n = nodes(everyState().getValue("numbers-only"), WidgetPlan.LIST)
        assertTrue(n.texts().none { "Shop" in it || "Search" in it })
        assertTrue(n.any { (it.action() as? StartActivityIntentAction)?.intent?.getStringExtra("path") == "/account#devices" })
    }

    /** Every button and every row is at least 48 dp high, whatever the font size. */
    @Test
    fun touchTargetsAreLargeEnough() {
        for (f in listOf(0.85f, 1f, 2f)) assertTrue(WidgetPlan.button(AndroidTextFit(scaled(f))) >= 48f)
    }
}
