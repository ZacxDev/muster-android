package dev.zacx.muster.feature.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.ui.unit.DpSize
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

    private fun nodes(v: WidgetView, size: DpSize, font: Float = 1f): List<Emittable> {
        val out = mutableListOf<Emittable>()
        val context = scaled(font)
        runGlanceAppWidgetUnitTest(20.seconds) {
            setContext(context)
            setAppWidgetSize(size)
            provideComposable { WidgetContent(v, RealActions(context, v.tenant, 1, ::open)) }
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
            if (nodes(v, size).texts().any { it in clear }) drew += name
        }
        assertEquals(setOf("clear", "clear-nobody-working"), drew)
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
        // The control: a confirmed nothing is a 0 in the strip.
        assertTrue("0" in nodes(everyState().getValue("clear"), WidgetPlan.STRIP).texts())
    }

    /** What is no longer certain says when it is from, at every size (the one-line size: to a screen reader, and in its words). */
    @Test
    fun whatIsNotCertainSaysItsAge() {
        for (font in listOf(1f, 2f)) for (name in listOf("old", "unreachable", "clear-old", "clear-unreachable")) for (size in WidgetPlan.SIZES) {
            val n = nodes(everyState().getValue(name), size, font)
            val age = n.any { it.tag() == Tags.AGE } || (size == WidgetPlan.LINE && n.any { it.tag() == Tags.HEADLINE })
            assertTrue("$name $size font $font", age)
        }
        // Its timers stand still: nothing counts on as if it were known.
        val running = { name: String -> nodes(everyState().getValue(name), WidgetPlan.LIST).count { it::class.java.simpleName == "EmittableAndroidRemoteViews" } }
        assertEquals(2, running("ready"))
        assertEquals(0, running("old"))
        assertEquals(0, running("unreachable"))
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
        assertTrue(listOf(who, question, "1 of 2", "Compact", "With photo", "Open").all { has(WidgetPlan.CARD, it) })
        assertTrue(listOf("Compact", "With photo").all { has(WidgetPlan.CARD_LOW, it) })
        for (large in listOf(WidgetPlan.LIST, WidgetPlan.TALL, WidgetPlan.WIDE)) {
            assertTrue(
                "$large",
                listOf(who, question, "Compact", "Invoice export: Approve the plan?", "Search speed-up", "5 working", "Docs refresh", "3 finished", "Login page", "Chief", "New task")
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
