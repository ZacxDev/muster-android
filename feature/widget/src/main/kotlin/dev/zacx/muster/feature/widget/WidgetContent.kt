package dev.zacx.muster.feature.widget

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.text.BidiFormatter
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.semantics.testTag
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.model.PhoneSummary.AgentState
import dev.zacx.muster.core.model.PhoneSummary.WorkState

/*
 * The widget's layouts, one per WidgetPlan.Shape. What to show was decided
 * before (WidgetView: what is true; WidgetPlan: what fits); this only draws it.
 *
 * 🔴 A Glance container keeps its first TEN children and drops the rest without
 * a word (RemoteViewsTranslator.setChildren). Every list here is a LazyColumn
 * with one element per item, and WidgetContentTest counts the others. Nor may
 * anything lie more than TEN deep: that is an error, and nothing is drawn.
 */

/** What the numbers open on a server that does not name its own pages ([PhoneSummary.Links]). muster sends an unknown path to its home page. */
internal object MusterPages {
    const val NEEDS_YOU = "/attention"
    const val AGENTS = "/agents"
    const val PAGES = "/pages"

    /** Its home page, said by name: a tap with no page at all only brings up whatever the app showed last. */
    const val HOME = "/"

    /** Where the signed-in person sets this phone to numbers only, or back. */
    const val DEVICES = "/account#devices"
}

/** The most rows of the chief's work and of pages; the rest is one row that opens them all. The server lists ten questions and thirty agents at most. */
internal const val MAX_ROWS = 30

internal object Tags {
    const val ANSWER = "answer"
    const val AGE = "age"
    const val NOTE = "note"
    const val QUESTION = "question"
    const val REFRESH = "refresh"
    const val NEW_TASK = "new-task"
    const val CHIEF = "chief"
    const val OPEN = "open"
    const val HEADLINE = "headline"
    const val MESSAGE = "message"
    const val SERVER = "server"
    const val CONTEXT = "context"
    const val WAITED = "waited"
    const val NEXT = "next"

    /** And the tab's key. */
    const val TAB = "tab-"
    const val LINE = "line-"
    const val BADGE = "badge"
    const val HEAD = "head"
    const val TITLE = "title"
    const val ROW = "row"
    const val LINK = "link"
    const val EMPTY = "empty"
}

/** One of muster's colours, the same in light and dark: see values/colors.xml. */
@SuppressLint("RestrictedApi")
private fun colour(@ColorRes id: Int): ColorProvider = ColorProvider(id)

private val text get() = colour(R.color.widget_fg)
private val second get() = colour(R.color.widget_fg2)
private val dim get() = colour(R.color.widget_muted)
private val accent get() = colour(R.color.widget_accent)
private val error get() = colour(R.color.widget_error)

/** Everything the layouts read. */
private class Scene(val v: WidgetView, val plan: WidgetPlan, val words: WidgetWords, val act: WidgetActions, val fit: TextFit, layout: DpSize) {
    /** Room for the content, dp. */
    val width = plan.size.width.value - 2 * Sizes.PAD
    val height = plan.size.height.value - 2 * WidgetPlan.padding(plan.shape)

    /** Whether the launcher shows this layout now: always, when it does not say. */
    val shown = v.sizes.isEmpty() || v.sizes.any { WidgetPlan.shownIn(it) == layout }

    fun onOneLine(s: String, sp: Float = Sizes.SMALL, within: Float = width, bold: Boolean = false) = fit.width(s, sp, bold) <= within

    val main: ColorProvider get() = if (v.uncertain) dim else text

    /** For a number that asks for something: not for a 0, and not for what is no longer certain. */
    fun alert(n: Int?): ColorProvider = if (v.uncertain || n == null || n == 0) main else accent

    /** The ONE button that stands out: the first answer, else what opens the question, else a new task. None while nothing is certain. */
    enum class Primary { ANSWER, OPEN, TASK, NONE }

    val primary: Primary = when {
        v.uncertain -> Primary.NONE
        plan.answers.isNotEmpty() -> Primary.ANSWER
        plan.open -> Primary.OPEN
        else -> Primary.TASK
    }

    private val links = v.summary?.links
    val needsYou = links?.needsYou ?: MusterPages.NEEDS_YOU
    val working = links?.working ?: MusterPages.AGENTS
    val finished = links?.finished ?: MusterPages.AGENTS
    val settings = links?.settings ?: MusterPages.DEVICES
    val pages = links?.pages ?: MusterPages.PAGES
    val chief = v.summary?.chief?.path ?: MusterPages.HOME

    /** The whole of what [t] shows a part of. */
    fun list(t: WidgetTab): String = when (t) {
        WidgetTab.OVERVIEW -> MusterPages.HOME
        WidgetTab.CHIEF -> chief
        WidgetTab.SESSIONS -> working
        WidgetTab.ASKS -> needsYou
        WidgetTab.PAGES -> pages
    }
}

private fun GlanceModifier.onTap(a: Action?): GlanceModifier = if (a == null) this else clickable(a)

private fun GlanceModifier.spoken(s: String): GlanceModifier = semantics { contentDescription = s }

private fun GlanceModifier.tag(t: String): GlanceModifier = semantics { testTag = t }

private fun GlanceModifier.spokenToo(s: String, t: String): GlanceModifier = semantics {
    testTag = t
    contentDescription = s
}

/**
 * Every text goes through here. In a right-to-left layout each is marked with
 * its own direction, or an English question gets its "?" on the wrong side.
 * [bold] is muster's font-medium. It is measured as bold, which is a little
 * wider, so what fits by the measure fits.
 */
@Composable
private fun Words(
    s: String,
    colour: ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
    size: Float = Sizes.BODY,
    bold: Boolean = false,
    lines: Int = 1,
    align: TextAlign = TextAlign.Start,
) = Text(
    if (LocalContext.current.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) BidiFormatter.getInstance(true).unicodeWrap(s) else s, modifier,
    TextStyle(color = colour, fontSize = size.sp, fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal, textAlign = align), maxLines = lines,
)

/** The whole widget at the size it is composed for. */
@Composable
internal fun WidgetContent(v: WidgetView, act: WidgetActions) {
    val context = LocalContext.current
    val words = WidgetWords(context)
    val fit = AndroidTextFit(context)
    val plan = WidgetPlan.of(LocalSize.current, v, fit, words)
    val scene = Scene(v, plan, words, act, fit, LocalSize.current)
    val whole = when (v.state) {
        WidgetView.State.CHOOSE_SERVER -> act.choose()
        WidgetView.State.UNREACHABLE -> act.refresh()
        // 🔴 What no row or button covers opens a page too, and names it: a tap never only brings up what the app showed last.
        WidgetView.State.READY -> act.open(if (plan.shape == WidgetPlan.Shape.TABS) scene.list(v.tab) else scene.needsYou)
        WidgetView.State.UNPAIRED -> act.open(MusterPages.DEVICES)
        else -> act.open(MusterPages.HOME)
    }
    var frame = GlanceModifier.fillMaxSize().appWidgetBackground()
        .background(ImageProvider(R.drawable.widget_card))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) frame = frame.cornerRadius(R.dimen.widget_radius)
    Box(
        (if (plan.shape == WidgetPlan.Shape.TABS && v.state == WidgetView.State.READY) frame else frame.padding(horizontal = Sizes.PAD.dp, vertical = WidgetPlan.padding(plan.shape).dp)).onTap(whole),
        contentAlignment = Alignment.TopStart,
    ) {
        when {
            v.state != WidgetView.State.READY -> Message(scene)
            plan.shape == WidgetPlan.Shape.LINE -> OneLine(scene)
            plan.shape == WidgetPlan.Shape.SMALL -> Small(scene)
            plan.shape == WidgetPlan.Shape.SQUARE -> Square(scene)
            plan.shape == WidgetPlan.Shape.STRIP -> Strip(scene)
            else -> Tabs(scene)
        }
    }
}

// --- nothing to draw yet ----------------------------------------------------------

@Composable
private fun Message(s: Scene) {
    val low = s.plan.shape in setOf(WidgetPlan.Shape.LINE, WidgetPlan.Shape.SMALL, WidgetPlan.Shape.STRIP)
    val whole = if (s.v.refreshing) s.words.text(R.string.widget_updating) else s.words.message(s.v.state)
    val size = if (low) Sizes.SMALL else Sizes.BODY
    val lines = s.fit.lines(whole, size, s.width)
    val m = if (lines * s.fit.line(size) <= s.height) whole else s.words.messageShort(s.v.state)
    Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
        if (!low && s.v.server != null && m == whole) Words(s.v.server, dim, size = Sizes.SMALL)
        Words(
            m, text,
            GlanceModifier.semantics {
                testTag = Tags.MESSAGE
                contentDescription = whole
            },
            size = size, lines = if (m == whole) lines else (s.height / s.fit.line(size)).toInt().coerceIn(1, 2), align = TextAlign.Center,
        )
    }
}

// --- small sizes ------------------------------------------------------------------

/** The smallest letter of a time, sp. Only the largest text settings come near it, where it is still drawn at about twice that. */
private const val SMALLEST = 4f

/** One line, or two very small ones: what there is, and when that was. */
@Composable
private fun OneLine(s: Scene) {
    val at = s.words.stamp(s.v.readAt, s.v.now)
    val spoken = s.words.headline(s.v) + ". " + s.words.ageSpoken(s.v)
    val tap = s.act.open(s.needsYou)
    if (s.plan.level == 0) {
        Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            val one = s.words.headlineShort(s.v) { s.onOneLine(it, bold = true) }
            Words(
                one, s.alert(s.words.count(s.v)),
                GlanceModifier.semantics {
                    testTag = Tags.HEADLINE
                    contentDescription = spoken
                }.onTap(tap),
                size = Sizes.SMALL, bold = true,
            )
            Foot(s, narrow = true)
        }
        return
    }
    // Large text: "All clear · 14:32", or the number alone beside the time. Never the one without the other.
    val fits = { x: String -> s.onOneLine(x, bold = true) }
    val short = s.words.text(R.string.widget_join, s.words.headline(s.v, short = true), at).takeIf { s.v.headline != WidgetView.Headline.WasClear }
    val all = listOfNotNull(
        s.v.serverShort?.let { name -> short?.let { s.words.text(R.string.widget_join, it, name) } },
        short, s.words.text(R.string.widget_join, s.words.number(s.words.count(s.v)), at),
        s.words.numberAndDay(s.v),
    )
    val one = all.firstOrNull(fits) ?: all.last()
    // The last resort is a smaller letter, not a missing time.
    val size = if (fits(one)) Sizes.SMALL else (Sizes.SMALL * 0.94f * s.width / s.fit.width(one, Sizes.SMALL, bold = true)).coerceAtLeast(SMALLEST)
    Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Words(
            one, s.main,
            GlanceModifier.semantics {
                testTag = Tags.AGE
                contentDescription = spoken
            }.onTap(tap),
            size = size, bold = true,
        )
    }
}

/** "2 need you", or the sentence that there is nothing, in at most [room] dp of height. [narrow]: two cells wide. */
@Composable
private fun Headline(s: Scene, narrow: Boolean, room: Float = s.height, small: Boolean = false) {
    val h = s.v.headline
    val n = (h as? WidgetView.Headline.Count)?.n
    val digits = s.words.number(n)
    val digitSize = if ((narrow && digits.length > 1) || s.fit.line(Sizes.BIG) > room) Sizes.NUMBER else Sizes.BIG
    // The big number, while it and every word beside it can be drawn whole (at the largest text sizes they cannot).
    val beside = s.width - s.fit.width(digits, digitSize, bold = true) - Sizes.GAP
    val word = s.words.needWord(n)
    val wordLines = if (s.fit.width(word, Sizes.BODY, bold = true) <= beside) 1 else 2
    val big = !small && (h is WidgetView.Headline.Count || h is WidgetView.Headline.Unknown) &&
        s.fit.line(digitSize) <= room && wordLines * s.fit.line(Sizes.BODY) <= room &&
        word.split(' ').all { s.fit.width(it, Sizes.BODY, bold = true) <= beside }
    val mod = GlanceModifier.fillMaxWidth().semantics {
        testTag = Tags.HEADLINE
        contentDescription = s.words.headline(s.v)
    }.onTap(s.act.open(s.needsYou))
    if (!big) {
        val long = s.words.headline(s.v)
        val size = if (small) Sizes.SMALL else Sizes.BODY
        val lines = if (small) 1 else (room / s.fit.line(Sizes.BODY)).toInt().coerceIn(1, 2)
        val fits = { x: String -> s.fit.lines(x, size, s.width, bold = true) <= lines }
        val short = small || (narrow && h !is WidgetView.Headline.Clear) || !fits(long)
        val sentence = if (short) s.words.headlineShort(s.v, fits) else long
        Words(sentence, s.main, mod, size = size, bold = true, lines = lines)
        return
    }
    Row(mod, verticalAlignment = Alignment.CenterVertically) {
        Words(digits, s.alert(n), size = digitSize, bold = true)
        Spacer(GlanceModifier.width(Sizes.GAP.dp))
        Words(word, s.main, GlanceModifier.defaultWeight(), bold = true, lines = wordLines)
    }
}

/**
 * 🔴 When what is shown was read: in every layout, in every state, first of all
 * when all is well. A widget whose app is stopped goes on saying "nothing
 * needs you" for days, and this is all that tells. Beside it, whose it is when
 * the phone has several servers. [room]: under a heading, in so many dp.
 */
@Composable
private fun Foot(s: Scene, narrow: Boolean = false, middle: Boolean = true, room: Float? = null) {
    val wide = room ?: s.width
    // Under the overview's heading, which is the server's name, it is not said twice.
    val name = s.v.server.takeIf { room == null || s.v.tab != WidgetTab.OVERVIEW }
    // What stands beside it has its share; a time that would be cut takes most of that back.
    fun room(share: Float) = wide - (if (name == null) 0f else minOf(wide * share, s.fit.width(s.v.serverShort.orEmpty(), Sizes.SMALL) + Sizes.GAP))
    val short = narrow || name != null && !s.v.unreachable
    val first = s.words.age(s.v, short) { s.onOneLine(it, within = room(0.4f)) }
    val left = room(if (s.onOneLine(first, within = room(0.4f))) 0.4f else 0.2f)
    val age = s.words.age(s.v, short) { s.onOneLine(it, within = left) }
    // The last resort is a smaller letter, never a time that is cut.
    val size = if (s.onOneLine(age, within = left)) Sizes.SMALL else (Sizes.SMALL * 0.94f * left / s.fit.width(age, Sizes.SMALL)).coerceAtLeast(SMALLEST)
    val spare = wide - s.fit.width(age, size) - Sizes.GAP
    val start = if (name == null) "" else if (s.onOneLine(name, within = spare)) name else s.v.serverShort.orEmpty()
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val alone = start.isEmpty() && !narrow && middle && room == null
        if (start.isNotEmpty() || alone) {
            Words(start, dim, if (name == null) GlanceModifier.defaultWeight() else GlanceModifier.defaultWeight().spokenToo(name, Tags.SERVER), size = Sizes.SMALL)
        }
        Words(
            age, dim,
            (if (start.isEmpty()) GlanceModifier else GlanceModifier.padding(start = Sizes.GAP.dp)).semantics {
                testTag = Tags.AGE
                contentDescription = s.words.ageSpoken(s.v)
            },
            size = size,
        )
        // With nothing beside it, in the middle.
        if (alone) Spacer(GlanceModifier.defaultWeight())
    }
}

@Composable
private fun Small(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Headline(s, narrow = true, room = s.height - s.fit.line(Sizes.SMALL), small = s.plan.level > 0)
        Spacer(GlanceModifier.defaultWeight())
        Foot(s, narrow = true)
    }
}

@Composable
private fun Square(s: Scene) {
    val d = s.v.top
    Column(GlanceModifier.fillMaxSize()) {
        Headline(s, narrow = true)
        if (d != null) {
            Column(GlanceModifier.fillMaxWidth().onTap(s.act.open(d.path ?: s.needsYou))) {
                if (s.plan.header) Words(d.who, s.main, bold = true)
                Words(d.line.ifEmpty { d.who }, s.main, GlanceModifier.tag(Tags.QUESTION), lines = s.plan.questionLines)
                val waited = s.words.waited(s.v, d)
                if (s.plan.waited && waited != null) {
                    val long = s.words.text(R.string.widget_waiting, waited)
                    Words(if (s.onOneLine(long)) long else waited, dim, GlanceModifier.tag(Tags.WAITED), size = Sizes.SMALL)
                }
            }
        }
        if (s.plan.countLines > 0) {
            Column(GlanceModifier.fillMaxWidth().padding(top = Sizes.GAP.dp).onTap(s.act.open(s.working))) {
                s.words.countLines(s.v).take(s.plan.countLines).forEach { Words(it, dim, size = Sizes.SMALL) }
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        Foot(s, narrow = true)
    }
}

@Composable
private fun Strip(s: Scene) {
    if (s.plan.level == 2) {
        // Large text: a sentence, so that the time still fits under it.
        Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Headline(s, narrow = false, room = s.height - s.fit.line(Sizes.SMALL), small = true)
            Foot(s, middle = false)
        }
        return
    }
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            val n = s.words.count(s.v)
            val at = GlanceModifier.defaultWeight().fillMaxHeight()
            Number(s, n, s.words.needWord(n), s.words.needSpoken(n), at, s.alert(n), s.needsYou)
            Counts(s, at, others = 2, first = s.words.needWord(n))
        }
        Foot(s)
    }
}

/** Working and finished as large numbers: at most [others] of them, and only as many as can be read whole beside [first]. */
@Composable
private fun RowScope.Counts(s: Scene, at: GlanceModifier, others: Int, first: String? = null) {
    val sum = s.v.summary ?: return
    val c = sum.counts
    val all = listOf(
        Triple(c.working, R.string.widget_working, s.working), Triple(c.finished, R.string.widget_finished, s.finished),
    ).filter { it.first != null || sum.partial }.take(others)
    val lead = if (first == null) 0 else 1
    val k = (all.size downTo 1).firstOrNull { k ->
        (listOfNotNull(first) + all.take(k).map { s.words.text(it.second) }).all { s.onOneLine(it, within = s.width / (k + lead) - 2) }
    } ?: 0
    all.take(k).forEach { (n, word, path) -> Number(s, n, s.words.text(word), s.words.countNamed(n, word), at, s.main, path) }
}

@Composable
private fun Number(s: Scene, n: Int?, word: String, spoken: String, modifier: GlanceModifier, colour: ColorProvider, path: String) {
    Column(
        modifier.spoken(spoken).onTap(s.act.open(path)),
        verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Words(s.words.number(n), colour, size = if (s.plan.level > 0) Sizes.BODY else Sizes.NUMBER, bold = true, align = TextAlign.Center)
        Words(word, s.main, size = Sizes.SMALL, align = TextAlign.Center)
    }
}

// --- four cells by two and up: tabs -------------------------------------------------

/** muster's own glyph for each kind of thing (web/badge-src), and its home. */
@DrawableRes
private fun icon(t: WidgetTab): Int = when (t) {
    WidgetTab.OVERVIEW -> R.drawable.widget_ic_overview
    WidgetTab.CHIEF -> R.drawable.widget_ic_chief
    WidgetTab.SESSIONS -> R.drawable.widget_ic_sessions
    WidgetTab.ASKS -> R.drawable.widget_ic_asks
    WidgetTab.PAGES -> R.drawable.widget_ic_pages
}

@Composable
private fun Icon(@DrawableRes id: Int, colour: ColorProvider, size: Float = Sizes.ICON) =
    Image(ImageProvider(id), contentDescription = null, modifier = GlanceModifier.size(size.dp), colorFilter = ColorFilter.tint(colour))

@Composable
private fun Rule() = Spacer(GlanceModifier.fillMaxWidth().height(Sizes.RULE.dp).background(R.color.widget_line))

/**
 * The tabs, what the open one holds, and when that was read. 🔴 Each tab's tree
 * differs from every other's (the line under the open one is an element of
 * another kind), so Glance gives each a layout of its own and the launcher
 * builds it afresh: a list never opens scrolled to where another tab's was.
 */
@Composable
private fun Tabs(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth().height(s.plan.bar.dp).padding(horizontal = Sizes.BAR_PAD.dp)) {
            WidgetTab.entries.forEach { TabButton(s, it, GlanceModifier.defaultWeight().fillMaxHeight()) }
        }
        Rule()
        if (s.plan.head > 0f) Head(s)
        val body = GlanceModifier.fillMaxWidth().defaultWeight()
        when (s.v.tab) {
            WidgetTab.OVERVIEW -> OverviewBody(s, body)
            WidgetTab.ASKS -> AsksBody(s, body)
            else -> Rows(s, items(s), body)
        }
        if (s.plan.head == 0f) {
            Box(GlanceModifier.fillMaxWidth().padding(horizontal = Sizes.PAD.dp).onTap(s.act.open(s.list(s.v.tab)))) { Foot(s) }
        }
        Spacer(GlanceModifier.height(Sizes.BOTTOM.dp))
    }
}

/** internal/ui/tabs.go, tabClass: the open tab's words are bright and a line in the accent is under it. */
@Composable
private fun TabButton(s: Scene, t: WidgetTab, modifier: GlanceModifier) {
    val open = s.v.tab == t
    val colour = if (open) text else dim
    val cell = (s.plan.size.width.value - 2 * Sizes.BAR_PAD) / WidgetTab.entries.size
    // muster draws no 0.
    val n = s.v.count(t)?.takeIf { it > 0 }?.let(s.words::badge)
    val beside = n != null && Sizes.ICON + 2 + s.fit.width(n, Sizes.BADGE, bold = true) + 2 * BADGE_PAD <= cell
    Column(
        modifier.spokenToo(s.words.tabSpoken(s.v, t), Tags.TAB + t.key).onTap(s.act.tab(t)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(GlanceModifier.fillMaxWidth().defaultWeight().padding(top = Sizes.BAR_TOP.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon(t), colour)
                    if (beside) {
                        Spacer(GlanceModifier.width(2.dp))
                        Badge(n.orEmpty(), t == WidgetTab.ASKS && !s.v.uncertain)
                    }
                }
                // Large text: the icons stand alone, and a count under its icon.
                if (s.plan.label > 0f) Words(s.words.tab(t), colour, size = s.plan.label, bold = true, align = TextAlign.Center)
                else if (n != null && !beside) Words(n, if (t == WidgetTab.ASKS && !s.v.uncertain) accent else colour, size = Sizes.BADGE, bold = true, align = TextAlign.Center)
            }
        }
        if (open) Box(GlanceModifier.fillMaxWidth().height(2.dp).background(R.color.widget_accent)) {} else Spacer(GlanceModifier.height(2.dp))
    }
}

/** Left and right of the number in a count. */
private const val BADGE_PAD = 5f

/** What waits for you is in the accent; any other count is quiet. */
@Composable
private fun Badge(n: String, alert: Boolean) =
    Box(GlanceModifier.background(ImageProvider(if (alert) R.drawable.widget_badge else R.drawable.widget_pill)).padding(horizontal = BADGE_PAD.dp, vertical = 1.dp)) {
        Words(n, if (alert) colour(R.color.widget_on_accent) else second, GlanceModifier.tag(Tags.BADGE), size = Sizes.BADGE, bold = true)
    }

/** What the tab holds, in a few words, and when that was read; a tap opens all of it in muster. Beside it a new task, and refresh. */
@Composable
private fun Head(s: Scene) {
    val t = s.v.tab
    val new = newTaskInHead(s)
    val room = headRoom(s)
    val title = heading(s)
    Row(GlanceModifier.fillMaxWidth().height(s.plan.head.dp).padding(start = Sizes.PAD.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            GlanceModifier.defaultWeight().fillMaxHeight().tag(Tags.HEAD).onTap(s.act.open(s.list(t))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val tag = when {
                    t == WidgetTab.ASKS -> Tags.HEADLINE
                    t == WidgetTab.OVERVIEW && s.v.server != null -> Tags.SERVER
                    else -> Tags.TITLE
                }
                Words(title, if (t == WidgetTab.ASKS) s.alert(s.words.count(s.v)) else s.main, GlanceModifier.tag(tag), bold = true)
                Icon(R.drawable.widget_ic_open, dim, CHEVRON)
            }
            Foot(s, room = room)
        }
        if (new) IconButton(R.drawable.widget_ic_new, if (s.primary == Scene.Primary.TASK) accent else second, s.words.text(R.string.widget_new_task), Tags.NEW_TASK, s.act.newTask())
        IconButton(R.drawable.widget_ic_refresh, second, s.words.text(R.string.widget_refresh), Tags.REFRESH, s.act.refresh())
    }
}

private const val CHEVRON = 16f

private fun newTaskInHead(s: Scene) = s.v.canMessage && !s.plan.newTask

/** The heading's words have what its buttons leave. */
private fun headRoom(s: Scene) = s.plan.size.width.value - Sizes.PAD - (if (newTaskInHead(s)) 2 else 1) * Sizes.TOUCH

private fun heading(s: Scene): String = s.words.title(s.v, s.v.tab) { s.onOneLine(it, Sizes.BODY, within = headRoom(s) - CHEVRON, bold = true) }

@Composable
private fun IconButton(@DrawableRes id: Int, colour: ColorProvider, says: String, tag: String, action: Action?) =
    Box(GlanceModifier.size(Sizes.TOUCH.dp).spokenToo(says, tag).onTap(action), contentAlignment = Alignment.Center) { Icon(id, colour) }

// --- the overview ---------------------------------------------------------------------

/** One short line for each of the others; a tap goes to its tab, not to the app. */
@Composable
private fun OverviewBody(s: Scene, modifier: GlanceModifier) {
    if (s.plan.grid) {
        val says = Overview.of(s.v, s.words) { s.onOneLine(it, Sizes.BODY, within = WidgetPlan.tile(s.plan.size.width.value), bold = true) }
        Column(modifier.padding(horizontal = Sizes.PANEL_MARGIN.dp)) {
            says.chunked(2).forEach { two ->
                Spacer(GlanceModifier.height(Sizes.GAP.dp))
                Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    Tile(s, two[0], GlanceModifier.defaultWeight().fillMaxHeight())
                    Spacer(GlanceModifier.width(Sizes.GAP.dp))
                    Tile(s, two[1], GlanceModifier.defaultWeight().fillMaxHeight())
                }
            }
        }
        return
    }
    val room = s.plan.size.width.value - 2 * Sizes.PAD - Sizes.ICON - ICON_GAP
    val says = Overview.of(s.v, s.words) { s.onOneLine(it, Sizes.BODY, within = room, bold = true) }
    if (s.plan.lineHeight == 0f) {
        Rows(s, says.map { l -> Item(rowHeight(s), true) { h -> Line(s, l, h, room) } }, modifier)
        return
    }
    Column(modifier) {
        says.forEach { Line(s, it, s.plan.lineHeight, room) }
        if (s.plan.newTask) {
            Spacer(GlanceModifier.defaultWeight())
            Box(GlanceModifier.fillMaxWidth().padding(horizontal = Sizes.PANEL_MARGIN.dp)) {
                val label = s.words.text(R.string.widget_new_task)
                Button(label, label, s.act.newTask(), s.primary == Scene.Primary.TASK, Tags.NEW_TASK, GlanceModifier.fillMaxWidth())
            }
            Spacer(GlanceModifier.height(Sizes.GAP.dp))
        }
    }
}

private const val ICON_GAP = 12f

@Composable
private fun Tile(s: Scene, l: Overview.Line, modifier: GlanceModifier) {
    Row(
        modifier.background(ImageProvider(R.drawable.widget_panel)).padding(horizontal = Sizes.PANEL_PAD.dp).spokenToo(l.spoken, Tags.LINE + l.tab.key).onTap(s.act.tab(l.tab)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon(l.tab), if (l.alert) accent else second)
        Spacer(GlanceModifier.width(Sizes.GAP.dp))
        Column(GlanceModifier.defaultWeight()) {
            Words(l.lead, if (l.alert) accent else s.main, bold = true)
            if (l.detail.isNotEmpty()) Words(l.detail, dim, size = Sizes.SMALL)
        }
    }
}

@Composable
private fun Line(s: Scene, l: Overview.Line, height: Float, room: Float) {
    val lead = if (l.alert) accent else s.main
    Row(
        GlanceModifier.fillMaxWidth().height(height.dp).padding(horizontal = Sizes.PAD.dp).spokenToo(l.spoken, Tags.LINE + l.tab.key).onTap(s.act.tab(l.tab)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon(l.tab), if (l.alert) accent else second)
        Spacer(GlanceModifier.width(ICON_GAP.dp))
        if (height >= s.fit.line(Sizes.BODY) + s.fit.line(Sizes.SMALL) + 14) {
            Column(GlanceModifier.defaultWeight()) {
                Words(l.lead, lead, bold = true)
                if (l.detail.isNotEmpty()) Words(l.detail, dim, size = Sizes.SMALL)
            }
        } else {
            // The one that is somebody's own words gives way: a page's title, or what follows a number.
            val left = room - Sizes.PAD - s.fit.width(if (l.cuts) l.detail else l.lead, if (l.cuts) Sizes.SMALL else Sizes.BODY, bold = !l.cuts)
            val both = l.detail.isNotEmpty() && left >= s.fit.width(LEAST_DETAIL, Sizes.SMALL)
            Words(l.lead, lead, if (l.cuts || !both) GlanceModifier.defaultWeight() else GlanceModifier, bold = true)
            if (both) Words(l.detail, dim, (if (l.cuts) GlanceModifier else GlanceModifier.defaultWeight()).padding(start = Sizes.PAD.dp), size = Sizes.SMALL)
        }
    }
}

/** With room for less than this, a second text beside the first says nothing. */
private const val LEAST_DETAIL = "Which header"

// --- the asks -------------------------------------------------------------------------

@Composable
private fun Button(label: String, spoken: String, action: Action?, main: Boolean, tag: String, modifier: GlanceModifier) {
    val fit = AndroidTextFit(LocalContext.current)
    Box(
        modifier.height(WidgetPlan.button(fit).dp)
            .background(ImageProvider(if (main) R.drawable.widget_button_accent else R.drawable.widget_button_plain))
            .spokenToo(spoken, tag)
            .padding(horizontal = Sizes.BUTTON_PAD.dp)
            .onTap(action),
        contentAlignment = Alignment.Center,
    ) {
        Words(label, if (main) colour(R.color.widget_on_accent) else second, size = Sizes.BODY, bold = true, lines = 2, align = TextAlign.Center)
    }
}

@Composable
private fun AsksBody(s: Scene, modifier: GlanceModifier) {
    if (!s.plan.panel) {
        Rows(s, items(s), modifier)
        return
    }
    Column(modifier) {
        Spacer(GlanceModifier.height(Sizes.GAP.dp))
        Box(GlanceModifier.fillMaxWidth().padding(horizontal = Sizes.PANEL_MARGIN.dp)) {
            Top(s, GlanceModifier.fillMaxWidth().background(ImageProvider(R.drawable.widget_panel)).padding(Sizes.PANEL_PAD.dp))
        }
        if (s.plan.head > 0f) {
            Spacer(GlanceModifier.height(Sizes.GAP.dp))
            val rest = items(s)
            if (rest.isNotEmpty()) Rows(s, rest, GlanceModifier.fillMaxWidth().defaultWeight())
        }
    }
}

/** The most urgent question, why it is asked, what became of the last answer to it, and its buttons. */
@Composable
private fun Top(s: Scene, modifier: GlanceModifier) {
    val d = s.v.top ?: return
    val path = d.path ?: s.needsYou
    val note = s.v.note?.takeIf { it.ask == d.answer?.ask }
    Column(modifier) {
        Column(GlanceModifier.fillMaxWidth().onTap(s.act.open(path))) {
            if (s.plan.header) {
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Words(d.who, s.main, GlanceModifier.defaultWeight(), bold = true)
                    Words(s.words.position(s.v), dim, GlanceModifier.padding(start = Sizes.GAP.dp), size = Sizes.SMALL)
                }
                Spacer(GlanceModifier.height((Sizes.GAP / 2).dp))
            }
            Words(d.line.ifEmpty { d.who }, s.main, GlanceModifier.tag(Tags.QUESTION), lines = s.plan.questionLines)
            if (s.plan.contextLines > 0) {
                Words(
                    d.context.orEmpty(), dim, GlanceModifier.padding(top = (Sizes.GAP / 2).dp).tag(Tags.CONTEXT),
                    size = Sizes.SMALL, lines = s.plan.contextLines,
                )
            }
        }
        if (note != null && s.plan.noteLines > 0) {
            val said = when (s.plan.note) {
                WidgetPlan.Note.AGAIN -> s.words.text(R.string.widget_not_sent_again)
                WidgetPlan.Note.OPEN -> s.words.text(R.string.widget_not_sent_open)
                else -> s.words.note(note).orEmpty()
            }
            Words(
                said, if (note.state == AnswerNote.State.FAILED) error else dim, GlanceModifier.padding(top = (Sizes.GAP / 2).dp).tag(Tags.NOTE),
                size = Sizes.SMALL, lines = s.plan.noteLines,
            )
        }
        val options = d.answer?.options.orEmpty()
        Column(GlanceModifier.fillMaxWidth()) {
            s.plan.answers.forEach { row ->
                Row(GlanceModifier.fillMaxWidth().padding(top = Sizes.GAP.dp)) {
                    row.forEachIndexed { i, at ->
                        if (i > 0) Spacer(GlanceModifier.width(Sizes.GAP.dp))
                        val o = options[at]
                        Button(o, s.words.text(R.string.widget_answer_spoken, o), s.act.answer(d, o), at == 0 && s.primary == Scene.Primary.ANSWER, Tags.ANSWER, GlanceModifier.defaultWeight())
                    }
                }
            }
        }
        if (s.plan.open) {
            // A question with no buttons here is answered in muster: say so, and it is what to do, not what is missing.
            val label = s.words.text(if (d.id.startsWith("ask:") && note == null) R.string.widget_open_to_answer else R.string.widget_open_question)
            Spacer(GlanceModifier.height(Sizes.GAP.dp))
            Button(label, label, s.act.open(path), s.primary == Scene.Primary.OPEN, Tags.OPEN, GlanceModifier.fillMaxWidth())
        }
    }
}

// --- lists ----------------------------------------------------------------------------

/** One element of a list: its height before it is stretched, and whether it may be. */
private class Item(val height: Float, val grows: Boolean, val draw: @Composable (Float) -> Unit)

/** A list that scrolls. Its rows are stretched a little so that the last one in view is whole. */
@Composable
private fun Rows(s: Scene, items: List<Item>, modifier: GlanceModifier) {
    // Every row of every layout is sent to the launcher at once. One that this widget does not show now gets a few:
    // enough for the moment until it is drawn again at its new size.
    val shown = if (s.shown) items else items.take(ROWS_UNSEEN)
    val more = WidgetPlan.stretch(shown.map { it.height to it.grows }, s.plan.list)
    LazyColumn(modifier) {
        shown.forEach { i -> item { Box(GlanceModifier.fillMaxWidth()) { i.draw(i.height + if (i.grows) more else 0f) } } }
    }
}

private const val ROWS_UNSEEN = 5

/** The open tab's rows, or why there are none. */
private fun items(s: Scene): List<Item> {
    val sum = s.v.summary ?: return emptyList()
    val t = s.v.tab
    val rows = when (t) {
        WidgetTab.OVERVIEW -> emptyList()
        WidgetTab.ASKS -> sum.decisions.drop(if (s.plan.panel) 1 else 0).map { asking(s, it) }
        // What works first, then what went quiet; each in the server's order.
        WidgetTab.SESSIONS -> sum.agents.filter { it.state != AgentState.FINISHED }.sortedBy { it.state }.map { session(s, it) }
        WidgetTab.CHIEF -> (sum.chiefWork as? PhoneSummary.Area.Known)?.items.orEmpty().take(MAX_ROWS).map { work(s, it) }
        WidgetTab.PAGES -> (sum.pages as? PhoneSummary.Area.Known)?.items.orEmpty().take(MAX_ROWS).map { page(s, it) }
    }
    val out = mutableListOf<Item>()
    val news = sum.chief?.unread ?: 0
    val message = if (t == WidgetTab.CHIEF && news > 0) link(s, s.words.messages(news), s.list(t), Tags.CHIEF) else null
    // Two cells high there are two rows in view: they are for the work. (The overview says it there.)
    if (message != null && s.plan.head > 0f) out += message
    out += rows
    // Once: not again under a heading that says it.
    val why = s.words.empty(s.v, t)
    if (rows.isEmpty() && !(t == WidgetTab.ASKS && s.plan.panel) && (s.plan.head == 0f || why != heading(s))) out += said(s, why)
    val n = s.v.count(t)
    val listed = rows.size + if (t == WidgetTab.ASKS && s.plan.panel) 1 else 0
    when {
        sum.numbersOnly -> out += numbersOnly(s)
        t == WidgetTab.ASKS && s.v.unlisted > 0 && listed > 0 -> out += link(s, s.words.more(s.v.unlisted), s.needsYou)
        n != null && n > listed -> out += link(s, s.words.text(R.string.widget_see_all, n), s.list(t))
        // With no heading over the rows, this is the way to the whole list.
        s.plan.head == 0f && listed > 0 -> out += link(s, s.words.text(R.string.widget_see_all_unknown), s.list(t))
    }
    if (message != null && s.plan.head == 0f) out += message
    val finished = sum.counts.finished ?: 0
    if (t == WidgetTab.SESSIONS && finished > 0) out += link(s, s.words.named(finished, R.string.widget_finished), s.finished)
    return out
}

private fun rowHeight(s: Scene) = WidgetPlan.row(s.fit, s.plan.twoLine)

/** A row of muster's sidebar: the dot, the name, and a second line under it in a quieter voice. The whole row opens its own thing. */
private fun row(
    s: Scene,
    @DrawableRes dot: Int?,
    title: String,
    under: String,
    spoken: String,
    path: String?,
    at: String? = null,
    tag: String = Tags.ROW,
    underColour: ColorProvider = dim,
    underTag: String? = null,
    runs: Long? = null,
) = Item(rowHeight(s), true) { h ->
    Row(
        GlanceModifier.fillMaxWidth().height(h.dp).padding(horizontal = Sizes.PAD.dp).spokenToo(spoken, tag).onTap(s.act.open(path ?: s.list(s.v.tab))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Image(ImageProvider(dot), contentDescription = null, modifier = GlanceModifier.size(DOT.dp))
            Spacer(GlanceModifier.width(ICON_GAP.dp))
        }
        Column(GlanceModifier.defaultWeight()) {
            Words(title, s.main, bold = true)
            if (s.plan.twoLine && under.isNotEmpty()) Words(under, underColour, if (underTag == null) GlanceModifier else GlanceModifier.tag(underTag), size = Sizes.SMALL)
        }
        // The name comes first: with large text the time goes.
        if (at != null && s.onOneLine(at, within = s.width * 0.3f)) Words(at, dim, GlanceModifier.padding(start = Sizes.GAP.dp), size = Sizes.SMALL)
        else if (runs != null && s.onOneLine("0:00:00", within = s.width * 0.3f)) Running(runs)
    }
}

private const val DOT = 12f

private fun List<String?>.sentence(): String = filterNot { it.isNullOrEmpty() }.joinToString(", ")

private fun asking(s: Scene, d: PhoneSummary.Decision): Item {
    val waited = s.words.waited(s.v, d)
    val note = s.v.note?.takeIf { it.ask == d.answer?.ask }
    val said = note?.let { if (it.state == AnswerNote.State.FAILED) s.words.text(R.string.widget_not_sent_open) else s.words.note(it) }
    val title = d.who.ifEmpty { d.line }
    val under = said ?: d.line.takeIf { d.who.isNotEmpty() }.orEmpty()
    return row(
        s, R.drawable.widget_dot_needs, title, under, listOf(d.who, d.line, said, waited).sentence(), d.path ?: s.needsYou, at = waited,
        underColour = if (note?.state == AnswerNote.State.FAILED) error else dim, underTag = if (said != null) Tags.NOTE else Tags.NEXT,
    )
}

private fun session(s: Scene, a: PhoneSummary.Agent): Item {
    val works = a.state == AgentState.WORKING
    val gone = a.since?.let { (s.v.now - s.v.local(it)).coerceAtLeast(0) }
    val state = s.words.capital(s.words.agentState(a.state))
    val under = if (!works && gone != null) s.words.text(R.string.widget_quiet_for, s.words.ago(gone)) else state
    // Not known to be running still: when it began, not a clock that goes on by itself.
    val began = a.since?.let { s.words.clock(s.v.local(it), s.v.now) }
    val runs = gone.takeIf { works && !s.v.uncertain && s.words.canRun }
    val at = when {
        !works || gone == null || runs != null -> null
        s.v.uncertain -> s.words.text(R.string.widget_since, began.orEmpty()).takeIf { s.onOneLine(it, within = s.width * 0.3f) } ?: began
        else -> s.words.ago(gone)
    }
    val spoken = if (began == null) s.words.text(R.string.widget_agent_spoken, a.name, state) else s.words.text(R.string.widget_agent_spoken_since, a.name, state, began)
    return row(s, if (works && !s.v.uncertain) R.drawable.widget_dot_working else R.drawable.widget_dot_quiet, a.name, under, spoken, a.path ?: s.working, at, runs = runs)
}

private fun work(s: Scene, w: PhoneSummary.WorkItem): Item {
    val state = s.words.workState(w.state)?.let(s.words::capital)
    val dot = when (w.state) {
        // What may no longer be so has no bright dot.
        WorkState.WORKING -> if (s.v.uncertain) R.drawable.widget_dot_quiet else R.drawable.widget_dot_working
        WorkState.WAITING -> R.drawable.widget_dot_needs
        WorkState.QUEUED -> R.drawable.widget_dot_queued
        WorkState.FINISHED -> R.drawable.widget_dot_finished
        WorkState.OTHER -> R.drawable.widget_dot_quiet
    }
    val at = w.since?.let { s.words.ago((s.v.now - s.v.local(it)).coerceAtLeast(0)) }
    val under = listOf(state, w.who).filterNot { it.isNullOrEmpty() }.joinToString(" · ")
    return row(s, dot, w.title, under, listOf(w.title, state, w.who, at).sentence(), w.path ?: s.chief, at)
}

private fun page(s: Scene, p: PhoneSummary.Page): Item {
    val at = p.updatedAt?.let { s.words.updated((s.v.now - s.v.local(it)).coerceAtLeast(0)) }.orEmpty()
    return row(s, null, p.title, at, listOf(p.title, at).sentence(), p.path ?: s.pages)
}

private fun link(s: Scene, label: String, path: String, tag: String = Tags.LINK) = Item(rowHeight(s), true) { h ->
    Row(GlanceModifier.fillMaxWidth().height(h.dp).padding(horizontal = Sizes.PAD.dp).tag(tag).onTap(s.act.open(path)), verticalAlignment = Alignment.CenterVertically) {
        Words(label, accent, GlanceModifier.defaultWeight(), bold = true)
        Icon(R.drawable.widget_ic_open, dim, CHEVRON)
    }
}

/** A sentence in place of rows. */
private fun said(s: Scene, text: String): Item {
    val lines = s.fit.lines(text, Sizes.BODY, s.width).coerceAtMost(4)
    return Item(maxOf(Sizes.TOUCH, s.fit.block(lines, Sizes.BODY) + 2 * Sizes.PAD), false) { h ->
        Box(GlanceModifier.fillMaxWidth().height(h.dp).padding(horizontal = Sizes.PAD.dp), contentAlignment = Alignment.CenterStart) {
            Words(text, second, GlanceModifier.tag(Tags.EMPTY), lines = lines)
        }
    }
}

/** On a phone that is set to numbers only: that it is, and the page where its owner changes that. */
private fun numbersOnly(s: Scene): Item {
    val change = s.words.text(R.string.widget_change)
    val w = s.width - s.fit.width(change, Sizes.BODY, bold = true) - Sizes.PAD
    val text = s.words.text(R.string.widget_numbers_only)
    val lines = s.fit.lines(text, Sizes.SMALL, w).coerceAtMost(4)
    return Item(maxOf(Sizes.TOUCH, s.fit.block(lines, Sizes.SMALL) + 8), false) { h ->
        Row(GlanceModifier.fillMaxWidth().height(h.dp).padding(horizontal = Sizes.PAD.dp).onTap(s.act.open(s.settings)), verticalAlignment = Alignment.CenterVertically) {
            Words(text, dim, GlanceModifier.defaultWeight(), size = Sizes.SMALL, lines = lines)
            Words(change, accent, GlanceModifier.padding(start = Sizes.PAD.dp), bold = true)
        }
    }
}

/** A running time that counts in the launcher, with no update from the app. */
@Composable
private fun Running(elapsedMs: Long) {
    val rv = RemoteViews(LocalContext.current.packageName, R.layout.widget_chronometer)
    rv.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime() - elapsedMs, null, true)
    // A width of its own, or it takes the whole row and the name is gone. Room for the next digit as it counts.
    val widest = if (elapsedMs < 9 * 3_600_000L) "0:00:00" else "000:00:00"
    AndroidRemoteViews(rv, GlanceModifier.width((AndroidTextFit(LocalContext.current).width(widest, Sizes.SMALL) + 2).dp).fillMaxHeight())
}
