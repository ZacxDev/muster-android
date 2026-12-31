package dev.zacx.muster.feature.widget

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import androidx.glance.appwidget.lazy.LazyListScope
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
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

/*
 * The widget's layouts, one per WidgetPlan.Shape. What to show was decided
 * before (WidgetView: what is true; WidgetPlan: what fits); this only draws it.
 *
 * 🔴 A Glance container keeps its first TEN children and drops the rest without
 * a word (RemoteViewsTranslator.setChildren). Every list here is a LazyColumn
 * with one element per item, and WidgetContentTest counts the others.
 */

/** Pages of muster the numbers open. muster sends an unknown path to its home page. */
internal object MusterPages {
    const val NEEDS_YOU = "/attention"
    const val AGENTS = "/agents"

    /** Where the signed-in person sets this phone to numbers only, or back. */
    const val DEVICES = "/account#devices"
}

/** The most agent rows drawn; the rest is one row that opens them all. Every row is sent to the launcher, twice. */
internal const val MAX_AGENT_ROWS = 14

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
}

/**
 * A colour resource, for the launcher to resolve. Glance keeps this function
 * for its own library because a resource may be resolved in the app's process
 * or in the launcher's; from Android 12 it is the launcher (which is what the
 * wallpaper's colours and its dark mode need), and on 11 the app's own light
 * or dark colours, which follow the same system setting.
 */
@SuppressLint("RestrictedApi")
private fun colour(@ColorRes id: Int): ColorProvider = ColorProvider(id)

private val text get() = colour(R.color.widget_text)
private val dim get() = colour(R.color.widget_text_dim)
private val accent get() = colour(R.color.widget_accent)
private val error get() = colour(R.color.widget_error)

/** Everything the layouts read. */
private class Scene(val v: WidgetView, val plan: WidgetPlan, val words: WidgetWords, val act: WidgetActions, val fit: TextFit, size: DpSize) {
    /** Room for the content, dp. */
    val width = size.width.value - 2 * Sizes.PAD
    val height = size.height.value - 2 * WidgetPlan.padding(plan.shape)

    /** The same for one column of the two that a wide widget has. */
    val column = if (plan.shape == WidgetPlan.Shape.WIDE) (width - Sizes.COLUMN_GAP) / 2 else width

    fun onOneLine(s: String, sp: Float = Sizes.SMALL, within: Float = width, bold: Boolean = false) = fit.width(s, sp, bold) <= within

    val main: ColorProvider get() = if (v.uncertain) dim else text
    val strong: ColorProvider get() = if (v.uncertain) dim else accent
}

private fun GlanceModifier.onTap(a: Action?): GlanceModifier = if (a == null) this else clickable(a)

private fun GlanceModifier.spoken(s: String): GlanceModifier = semantics { contentDescription = s }

private fun GlanceModifier.tag(t: String): GlanceModifier = semantics { testTag = t }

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
    s, modifier,
    TextStyle(color = colour, fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, textAlign = align), maxLines = lines,
)

/** The whole widget at the size it is composed for. */
@Composable
internal fun WidgetContent(v: WidgetView, act: WidgetActions) {
    val context = LocalContext.current
    val words = WidgetWords(context)
    val note = v.note?.takeIf { it.ask == v.top?.answer?.ask }?.let(words::note)
    val fit = AndroidTextFit(context)
    val plan = WidgetPlan.of(LocalSize.current, v, fit, note)
    val scene = Scene(v, plan, words, act, fit, LocalSize.current)
    val line = plan.shape == WidgetPlan.Shape.LINE
    val whole = when (v.state) {
        WidgetView.State.CHOOSE_SERVER -> act.choose()
        WidgetView.State.UNREACHABLE -> act.refresh()
        else -> act.open(null)
    }
    var frame = GlanceModifier.fillMaxSize().appWidgetBackground()
        .background(ImageProvider(R.drawable.widget_card))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) frame = frame.cornerRadius(R.dimen.widget_radius)
    Box(
        frame.padding(horizontal = Sizes.PAD.dp, vertical = WidgetPlan.padding(plan.shape).dp).onTap(whole),
        contentAlignment = Alignment.TopStart,
    ) {
        when {
            v.state != WidgetView.State.READY -> Message(scene)
            line -> Line(scene)
            plan.shape == WidgetPlan.Shape.SMALL -> Small(scene)
            plan.shape == WidgetPlan.Shape.SQUARE -> Square(scene)
            plan.shape == WidgetPlan.Shape.STRIP -> Strip(scene)
            plan.shape == WidgetPlan.Shape.CARD -> Card(scene)
            plan.shape == WidgetPlan.Shape.LIST -> Large(scene)
            else -> Wide(scene)
        }
    }
}

// --- nothing to draw yet ----------------------------------------------------------

@Composable
private fun Message(s: Scene) {
    val low = s.plan.shape in setOf(WidgetPlan.Shape.LINE, WidgetPlan.Shape.SMALL, WidgetPlan.Shape.STRIP)
    val whole = if (s.v.refreshing) s.words.age(s.v) else s.words.message(s.v.state)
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

@Composable
private fun Line(s: Scene) {
    Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        val lines = if (2 * s.fit.line(Sizes.SMALL) <= s.height) 2 else 1
        Words(
            s.words.headlineShort(s.v) { s.fit.lines(it, Sizes.SMALL, s.width, bold = true) <= lines }, if (s.v.headline is WidgetView.Headline.Count) s.strong else s.main,
            GlanceModifier.semantics {
                testTag = Tags.HEADLINE
                contentDescription = s.words.headline(s.v) + ". " + s.words.ageSpoken(s.v)
            }.onTap(s.act.open(MusterPages.NEEDS_YOU)),
            size = Sizes.SMALL, bold = true, lines = lines,
        )
    }
}

/** "2 need you", or the sentence that there is nothing. [narrow]: two cells wide. */
@Composable
private fun Headline(s: Scene, narrow: Boolean) {
    val h = s.v.headline
    val n = (h as? WidgetView.Headline.Count)?.n
    val digits = s.words.number(n)
    val digitSize = if ((narrow && digits.length > 1) || s.fit.line(Sizes.BIG) > s.height) Sizes.NUMBER else Sizes.BIG
    // The big number, while it and every word beside it can be drawn whole (at the largest text sizes they cannot).
    val beside = s.width - s.fit.width(digits, digitSize, bold = true) - Sizes.GAP
    val big = !s.plan.compact && (h is WidgetView.Headline.Count || h is WidgetView.Headline.Unknown) &&
        s.fit.line(digitSize) <= s.height && s.words.needWord(n).split(' ').all { s.fit.width(it, Sizes.BODY, bold = true) <= beside }
    val mod = GlanceModifier.fillMaxWidth().semantics {
        testTag = Tags.HEADLINE
        contentDescription = s.words.headline(s.v)
    }.onTap(s.act.open(MusterPages.NEEDS_YOU))
    if (!big) {
        val long = s.words.headline(s.v)
        val size = if (s.plan.compact) Sizes.SMALL else Sizes.BODY
        val lines = if (s.plan.compact) 1 else (s.height / s.fit.line(Sizes.BODY)).toInt().coerceIn(1, 2)
        val fits = { x: String -> s.fit.lines(x, size, s.column, bold = true) <= lines }
        val short = s.plan.compact || (narrow && h !is WidgetView.Headline.Clear) || !fits(long)
        val sentence = if (short) s.words.headlineShort(s.v, fits) else long
        Words(
            sentence, s.main, mod, size = size, bold = true, lines = lines,
        )
        return
    }
    Row(mod, verticalAlignment = Alignment.CenterVertically) {
        Words(digits, s.strong, size = digitSize, bold = true)
        Spacer(GlanceModifier.width(Sizes.GAP.dp))
        Words(s.words.needWord(n), s.main, GlanceModifier.defaultWeight(), bold = true, lines = 2)
    }
}

@Composable
private fun Age(s: Scene, narrow: Boolean = false, modifier: GlanceModifier = GlanceModifier, align: TextAlign = TextAlign.Start) {
    Words(
        s.words.age(s.v, narrow) { s.onOneLine(it, within = s.column) }, dim,
        modifier.semantics {
            testTag = Tags.AGE
            contentDescription = s.words.ageSpoken(s.v)
        },
        size = Sizes.SMALL, align = align,
    )
}

@Composable
private fun Small(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Headline(s, narrow = true)
        Spacer(GlanceModifier.defaultWeight())
        if (s.plan.updated) Age(s, narrow = true)
    }
}

@Composable
private fun Square(s: Scene) {
    val d = s.v.top
    Column(GlanceModifier.fillMaxSize()) {
        Headline(s, narrow = true)
        if (d != null) {
            Column(GlanceModifier.fillMaxWidth().onTap(s.act.open(d.path))) {
                if (s.plan.header) Words(d.who, s.main, bold = true)
                Words(d.line.ifEmpty { d.who }, s.main, GlanceModifier.tag(Tags.QUESTION), lines = s.plan.questionLines)
                val waited = s.words.waited(s.v, d)
                if (s.plan.counts && waited != null) Words(LocalContext.current.getString(R.string.widget_waiting, waited), dim, size = Sizes.SMALL)
            }
        } else if (s.plan.counts) {
            Spacer(GlanceModifier.height(Sizes.GAP.dp))
            val c = s.v.summary!!.counts
            if (c.working != null || s.v.summary.partial) Words(s.words.number(c.working) + " " + s.words.agentState(AgentState.WORKING), dim, size = Sizes.SMALL)
            if (c.finished != null || s.v.summary.partial) Words(s.words.number(c.finished) + " " + s.words.agentState(AgentState.FINISHED), dim, size = Sizes.SMALL)
        }
        Spacer(GlanceModifier.defaultWeight())
        Age(s, narrow = true)
    }
}

@Composable
private fun Strip(s: Scene) {
    val sum = s.v.summary!!
    if (s.plan.compact && s.v.uncertain) {
        // Large text: the numbers on one line, so that their age still fits.
        Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Headline(s, narrow = false)
            Age(s)
        }
        return
    }
    Column(GlanceModifier.fillMaxSize()) {
        Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            // An old "nothing" is not a nothing now.
            val n = when (val h = s.v.headline) {
                is WidgetView.Headline.Count -> h.n
                WidgetView.Headline.Clear -> 0
                else -> null
            }
            val at = GlanceModifier.defaultWeight().fillMaxHeight()
            // With large text, as many as can be read whole; what needs you is always the first.
            val words = listOf(s.words.needWord(n), s.words.agentState(AgentState.WORKING), s.words.agentState(AgentState.FINISHED))
            val columns = (3 downTo 2).firstOrNull { k -> words.take(k).all { s.onOneLine(it, within = s.width / k - 2) } } ?: 1
            Number(s, n, s.words.needWord(n), s.words.needSpoken(n), at, s.strong, MusterPages.NEEDS_YOU)
            val c = sum.counts
            if (columns > 1 && (c.working != null || sum.partial)) {
                Number(s, c.working, s.words.agentState(AgentState.WORKING), s.words.countNamed(c.working, R.string.widget_working), at, s.main, MusterPages.AGENTS)
            }
            if (columns > 2 && (c.finished != null || sum.partial)) {
                Number(s, c.finished, s.words.agentState(AgentState.FINISHED), s.words.countNamed(c.finished, R.string.widget_finished), at, s.main, MusterPages.AGENTS)
            }
        }
        if (s.plan.updated) Age(s, modifier = GlanceModifier.fillMaxWidth(), align = TextAlign.Center)
    }
}

@Composable
private fun Number(s: Scene, n: Int?, word: String, spoken: String, modifier: GlanceModifier, colour: ColorProvider, path: String) {
    Column(
        modifier.spoken(spoken).onTap(s.act.open(path)),
        verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Words(s.words.number(n), colour, size = if (s.plan.compact) Sizes.BODY else Sizes.NUMBER, bold = true, align = TextAlign.Center)
        Words(word, s.main, size = Sizes.SMALL, align = TextAlign.Center)
    }
}

// --- the first question -------------------------------------------------------------

@Composable
private fun Button(label: String, spoken: String, action: Action?, main: Boolean, tag: String, modifier: GlanceModifier) {
    val fit = AndroidTextFit(LocalContext.current)
    Box(
        modifier.height(WidgetPlan.button(fit).dp)
            .background(ImageProvider(if (main) R.drawable.widget_button_accent else R.drawable.widget_button_plain))
            .semantics {
                testTag = tag
                contentDescription = spoken
            }
            .padding(horizontal = Sizes.BUTTON_PAD.dp)
            .onTap(action),
        contentAlignment = Alignment.Center,
    ) {
        Words(
            label, colour(if (main) R.color.widget_on_accent else R.color.widget_on_button), size = Sizes.BUTTON, bold = true, lines = 2,
            align = TextAlign.Center,
        )
    }
}

/** The most urgent question, what became of the last answer to it, and its buttons. Shared by every size from 4x2 up. */
@Composable
private fun Top(s: Scene) {
    val context = LocalContext.current
    val d = s.v.top
    if (d == null) {
        Column(GlanceModifier.fillMaxWidth()) {
            Headline(s, narrow = false)
            if (s.v.headline is WidgetView.Headline.Count) {
                if (s.v.summary?.numbersOnly != true) Words(context.getString(R.string.widget_see_them), dim, size = Sizes.SMALL)
                if (s.plan.open) {
                    Spacer(GlanceModifier.height(Sizes.GAP.dp))
                    val label = context.getString(R.string.widget_open_question)
                    Button(label, label, s.act.open(MusterPages.NEEDS_YOU), true, Tags.OPEN, GlanceModifier.fillMaxWidth())
                }
            }
        }
        return
    }
    val note = s.v.note?.takeIf { it.ask == d.answer?.ask }
    Column(GlanceModifier.fillMaxWidth()) {
        Column(GlanceModifier.fillMaxWidth().onTap(s.act.open(d.path))) {
            if (s.plan.header) {
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Words(d.who, s.main, GlanceModifier.defaultWeight(), bold = true)
                    Words(s.words.position(s.v), dim, GlanceModifier.padding(start = Sizes.GAP.dp), size = Sizes.SMALL)
                }
                Spacer(GlanceModifier.height((Sizes.GAP / 2).dp))
            }
            Words(d.line.ifEmpty { d.who }, s.main, GlanceModifier.tag(Tags.QUESTION), lines = s.plan.questionLines)
        }
        if (note != null && s.plan.noteLines > 0) {
            Spacer(GlanceModifier.height((Sizes.GAP / 2).dp))
            Words(
                s.words.note(note).orEmpty(), if (note.state == AnswerNote.State.FAILED) error else dim, GlanceModifier.tag(Tags.NOTE),
                size = Sizes.SMALL, lines = s.plan.noteLines,
            )
        }
        val options = d.answer?.options.orEmpty()
        Column(GlanceModifier.fillMaxWidth()) {
            s.plan.answers.forEach { row ->
                Column(GlanceModifier.fillMaxWidth()) {
                    Spacer(GlanceModifier.height(Sizes.GAP.dp))
                    Row(GlanceModifier.fillMaxWidth()) {
                        row.forEachIndexed { i, at ->
                            if (i > 0) Spacer(GlanceModifier.width(Sizes.GAP.dp))
                            val o = options[at]
                            Button(o, context.getString(R.string.widget_answer_spoken, o), s.act.answer(d, o), at == 0 && !s.v.uncertain, Tags.ANSWER, GlanceModifier.defaultWeight())
                        }
                    }
                }
            }
        }
        if (s.plan.open) {
            Spacer(GlanceModifier.height(Sizes.GAP.dp))
            val label = context.getString(R.string.widget_open_question)
            Button(label, label, s.act.open(d.path), s.plan.answers.isEmpty() && !s.v.uncertain, Tags.OPEN, GlanceModifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Card(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Top(s)
        Spacer(GlanceModifier.defaultWeight())
        if (s.plan.updated) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Beside the time only when both can be read whole.
                val counts = s.words.counts(s.v).takeIf { s.plan.counts && s.onOneLine(it + s.words.age(s.v), within = s.width - 2 * Sizes.GAP) }.orEmpty()
                Words(counts, dim, GlanceModifier.defaultWeight(), size = Sizes.SMALL)
                Age(s)
            }
        }
    }
}

// --- large sizes --------------------------------------------------------------------

@Composable
private fun Large(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Top(s)
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight().padding(top = Sizes.GAP.dp)) {
            otherDecisions(s)
            agents(s)
        }
        if (s.plan.updated) Age(s, modifier = GlanceModifier.fillMaxWidth(), align = TextAlign.Center)
        Footer(s)
    }
}

@Composable
private fun Wide(s: Scene) {
    Row(GlanceModifier.fillMaxSize()) {
        Column(GlanceModifier.defaultWeight().fillMaxHeight()) {
            Top(s)
            if ((s.v.summary?.decisions?.size ?: 0) > 1) {
                LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight().padding(top = Sizes.GAP.dp)) { otherDecisions(s) }
            } else {
                Spacer(GlanceModifier.defaultWeight())
            }
            if (s.plan.updated) Age(s, modifier = GlanceModifier.fillMaxWidth())
            Footer(s)
        }
        Spacer(GlanceModifier.width(Sizes.COLUMN_GAP.dp))
        LazyColumn(GlanceModifier.defaultWeight().fillMaxHeight()) { agents(s) }
    }
}

@Composable
private fun Footer(s: Scene) {
    val context = LocalContext.current
    Row(GlanceModifier.fillMaxWidth().padding(top = Sizes.GAP.dp), verticalAlignment = Alignment.CenterVertically) {
        val chief = s.v.summary?.chief
        if (chief != null) {
            val n = chief.unread ?: 0
            val label = if (n > 0) context.getString(R.string.widget_chief_new, n) else context.getString(R.string.widget_chief)
            Button(label, label, s.act.open(chief.path), false, Tags.CHIEF, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(Sizes.GAP.dp))
        }
        if (s.v.canMessage) {
            val label = context.getString(R.string.widget_new_task)
            Button(label, label, s.act.newTask(), true, Tags.NEW_TASK, GlanceModifier.defaultWeight())
        }
        if (chief == null && !s.v.canMessage) Spacer(GlanceModifier.defaultWeight())
        Box(
            GlanceModifier.size(Sizes.TOUCH.dp).semantics {
                testTag = Tags.REFRESH
                contentDescription = context.getString(R.string.widget_refresh)
            }.onTap(s.act.refresh()),
            contentAlignment = Alignment.Center,
        ) {
            Image(ImageProvider(R.drawable.widget_ic_refresh), contentDescription = null, modifier = GlanceModifier.size(24.dp))
        }
    }
}

private fun LazyListScope.otherDecisions(s: Scene) {
    s.v.summary?.decisions.orEmpty().drop(1).forEach { d ->
        item {
            val label = listOf(d.who, d.line).filter { it.isNotEmpty() }.joinToString(": ")
            val waited = s.words.waited(s.v, d)
            ListRow(s, R.drawable.widget_dot_needs, label, listOfNotNull(label, waited).joinToString(", "), s.act.open(d.path)) {
                if (waited != null) Words(waited, dim, size = Sizes.SMALL)
            }
        }
    }
}

private fun LazyListScope.agents(s: Scene) {
    val sum = s.v.summary ?: return
    val c = sum.counts
    if (sum.partial) item { Words(LocalContext.current.getString(R.string.widget_partial), dim, size = Sizes.SMALL, lines = 2) }
    if (sum.numbersOnly) {
        item { Words(s.words.counts(s.v, quiet = true), s.main, bold = true, lines = 2) }
        item {
            val context = LocalContext.current
            val change = context.getString(R.string.widget_change)
            Row(GlanceModifier.fillMaxWidth().height(maxOf(Sizes.TOUCH, 2 * s.fit.line(Sizes.SMALL) + 4).dp).onTap(s.act.open(MusterPages.DEVICES)), verticalAlignment = Alignment.CenterVertically) {
                Words(context.getString(R.string.widget_numbers_only), dim, GlanceModifier.defaultWeight(), size = Sizes.SMALL, lines = 2)
                Words(change, accent, size = Sizes.BUTTON, bold = true)
            }
        }
        return
    }
    val shown = sum.agents.take(MAX_AGENT_ROWS)
    val going = shown.filter { it.state != AgentState.FINISHED }
    val finished = shown.filter { it.state == AgentState.FINISHED }
    if (going.isNotEmpty()) {
        item { SectionTitle(s, listOfNotNull(title(s, c.working, AgentState.WORKING), title(s, c.quiet, AgentState.QUIET).takeIf { (c.quiet ?: 0) > 0 }).joinToString(" · ")) }
        going.forEach { a -> item { AgentRow(s, a) } }
    }
    if (finished.isNotEmpty()) {
        item { SectionTitle(s, title(s, c.finished, AgentState.FINISHED)) }
        finished.forEach { a -> item { AgentRow(s, a) } }
    }
    if (sum.agents.isEmpty() && c.working == 0 && !s.v.uncertain) {
        item { Words(LocalContext.current.getString(R.string.widget_no_agents), dim, size = Sizes.SMALL, lines = 2) }
    }
    val all = listOf(c.working, c.quiet, c.finished).sumOf { it ?: 0 }
    if (sum.agents.size > shown.size || (sum.agents.isNotEmpty() && all > shown.size)) {
        item {
            val more = LocalContext.current.getString(R.string.widget_more)
            Row(GlanceModifier.fillMaxWidth().height(rowHeight()).onTap(s.act.open(MusterPages.AGENTS)), verticalAlignment = Alignment.CenterVertically) {
                Words(more, accent, size = Sizes.BUTTON, bold = true)
            }
        }
    }
}

private fun title(s: Scene, n: Int?, state: AgentState): String = if (n == null) s.words.agentState(state) else "$n ${s.words.agentState(state)}"

@Composable
private fun SectionTitle(s: Scene, title: String) = Words(title, dim, GlanceModifier.padding(top = (Sizes.GAP / 2).dp), size = Sizes.SMALL, bold = true)

@Composable
private fun rowHeight() = maxOf(Sizes.TOUCH, AndroidTextFit(LocalContext.current).line(Sizes.BODY) + 8).dp

@Composable
private fun ListRow(s: Scene, @DrawableRes dot: Int, label: String, spoken: String, action: Action?, end: @Composable () -> Unit) {
    Row(GlanceModifier.fillMaxWidth().height(rowHeight()).spoken(spoken).onTap(action), verticalAlignment = Alignment.CenterVertically) {
        Image(ImageProvider(dot), contentDescription = null, modifier = GlanceModifier.size(8.dp))
        Spacer(GlanceModifier.width(8.dp))
        Words(label, s.main, GlanceModifier.defaultWeight())
        Spacer(GlanceModifier.width(8.dp))
        end()
    }
}

@Composable
private fun AgentRow(s: Scene, a: PhoneSummary.Agent) {
    val context = LocalContext.current
    val since = a.since?.let(s.v::local)
    val state = s.words.agentState(a.state)
    val spoken = if (since == null) {
        context.getString(R.string.widget_agent_spoken, a.name, state)
    } else {
        context.getString(R.string.widget_agent_spoken_since, a.name, state, s.words.clock(since, s.v.now))
    }
    val label = if (a.state == AgentState.QUIET) context.getString(R.string.widget_quiet_mark, a.name) else a.name
    val dot = if (a.state == AgentState.WORKING && !s.v.uncertain) R.drawable.widget_dot_working else R.drawable.widget_dot_quiet
    ListRow(s, dot, label, spoken, s.act.open(a.path)) {
        when {
            since == null -> Unit
            a.state == AgentState.FINISHED -> Words(s.words.clock(since, s.v.now), dim, size = Sizes.SMALL)
            a.state == AgentState.QUIET -> Words(s.words.ago((s.v.now - since).coerceAtLeast(0)), dim, size = Sizes.SMALL)
            // Not known to be running still: when it began, not a clock that goes on by itself.
            // The name comes first: with large text the time gets shorter, then goes.
            s.v.uncertain -> {
                val at = s.words.clock(since, s.v.now)
                val room = s.column * 0.45f
                val said = listOf(context.getString(R.string.widget_since, at), at).firstOrNull { s.onOneLine(it, within = room) }
                if (said != null) Words(said, dim, size = Sizes.SMALL)
            }
            else -> Running((s.v.now - since).coerceAtLeast(0))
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
