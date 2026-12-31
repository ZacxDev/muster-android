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
    const val SERVER = "server"
    const val CONTEXT = "context"
    const val WAITED = "waited"
    const val NEXT = "next"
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
private class Scene(val v: WidgetView, val plan: WidgetPlan, val words: WidgetWords, val act: WidgetActions, val fit: TextFit) {
    /** Room for the content, dp. */
    val width = plan.size.width.value - 2 * Sizes.PAD
    val height = plan.size.height.value - 2 * WidgetPlan.padding(plan.shape)

    /** The same for one column of the two that a wide widget has. */
    val column = if (plan.shape == WidgetPlan.Shape.WIDE) (width - Sizes.COLUMN_GAP) / 2 else width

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
}

private fun GlanceModifier.onTap(a: Action?): GlanceModifier = if (a == null) this else clickable(a)

private fun GlanceModifier.spoken(s: String): GlanceModifier = semantics { contentDescription = s }

private fun GlanceModifier.tag(t: String): GlanceModifier = semantics { testTag = t }

/**
 * Every text goes through here. In a right-to-left layout each is marked with
 * its own direction, or an English question gets its "?" on the wrong side.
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
    TextStyle(color = colour, fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, textAlign = align), maxLines = lines,
)

/** The whole widget at the size it is composed for. */
@Composable
internal fun WidgetContent(v: WidgetView, act: WidgetActions) {
    val context = LocalContext.current
    val words = WidgetWords(context)
    val fit = AndroidTextFit(context)
    val plan = WidgetPlan.of(LocalSize.current, v, fit, words)
    val scene = Scene(v, plan, words, act, fit)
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
            plan.shape == WidgetPlan.Shape.LINE -> Line(scene)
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
private fun Line(s: Scene) {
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
    val beside = s.column - s.fit.width(digits, digitSize, bold = true) - Sizes.GAP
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
        val fits = { x: String -> s.fit.lines(x, size, s.column, bold = true) <= lines }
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
 * the phone has several servers, else [beside] when both can be read whole.
 */
@Composable
private fun Foot(s: Scene, narrow: Boolean = false, beside: String = "", tap: Action? = null, middle: Boolean = true) {
    val name = s.v.server
    // What stands beside it has its share; a time that would be cut takes most of that back.
    fun room(share: Float) = s.column - (if (name == null) 0f else minOf(s.column * share, s.fit.width(s.v.serverShort.orEmpty(), Sizes.SMALL) + Sizes.GAP))
    val short = narrow || name != null && !s.v.unreachable
    val first = s.words.age(s.v, short) { s.onOneLine(it, within = room(0.4f)) }
    val room = room(if (s.onOneLine(first, within = room(0.4f))) 0.4f else 0.2f)
    // "Thu 14:32" without "Updated" when the counts then fit beside it.
    val spare = if (name == null && !s.v.uncertain && beside.isNotEmpty()) s.column - s.fit.width(beside, Sizes.SMALL) - 2 * Sizes.GAP else 0f
    val age = s.words.age(s.v, short) { s.onOneLine(it, within = spare) }.takeIf { spare > 0 && s.onOneLine(it, within = spare) }
        ?: s.words.age(s.v, short) { s.onOneLine(it, within = room) }
    // The last resort is a smaller letter, never a time that is cut.
    val size = if (s.onOneLine(age, within = room)) Sizes.SMALL else (Sizes.SMALL * 0.94f * room / s.fit.width(age, Sizes.SMALL)).coerceAtLeast(SMALLEST)
    val left = s.column - s.fit.width(age, size) - Sizes.GAP
    val start = if (name != null) (if (s.onOneLine(name, within = left)) name else s.v.serverShort.orEmpty()) else beside.takeIf { s.onOneLine(it, within = left - Sizes.GAP) }.orEmpty()
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val alone = start.isEmpty() && !narrow && middle
        if (start.isNotEmpty() || alone) {
            var m = GlanceModifier.defaultWeight()
            if (name != null) m = m.semantics { testTag = Tags.SERVER; contentDescription = name } else if (start.isNotEmpty()) m = m.onTap(tap)
            Words(start, dim, m, size = Sizes.SMALL)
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
            Column(GlanceModifier.fillMaxWidth().onTap(s.act.open(d.path))) {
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
        (listOfNotNull(first) + all.take(k).map { s.words.text(it.second) }).all { s.onOneLine(it, within = s.column / (k + lead) - 2) }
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

/** The most urgent question, why it is asked, what became of the last answer to it, and its buttons. Shared by every size from 4x2 up. */
@Composable
private fun Top(s: Scene) {
    val d = s.v.top
    if (d == null) {
        Column(GlanceModifier.fillMaxWidth()) {
            Headline(s, narrow = false)
            if (s.v.headline is WidgetView.Headline.Count) {
                if (s.v.summary?.numbersOnly != true) Words(s.words.text(R.string.widget_see_them), dim, size = Sizes.SMALL)
                if (s.plan.open) OpenButton(s, s.needsYou)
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
                Column(GlanceModifier.fillMaxWidth()) {
                    Spacer(GlanceModifier.height(Sizes.GAP.dp))
                    Row(GlanceModifier.fillMaxWidth()) {
                        row.forEachIndexed { i, at ->
                            if (i > 0) Spacer(GlanceModifier.width(Sizes.GAP.dp))
                            val o = options[at]
                            Button(o, s.words.text(R.string.widget_answer_spoken, o), s.act.answer(d, o), at == 0 && s.primary == Scene.Primary.ANSWER, Tags.ANSWER, GlanceModifier.defaultWeight())
                        }
                    }
                }
            }
        }
        if (s.plan.open) OpenButton(s, d.path)
    }
}

@Composable
private fun OpenButton(s: Scene, path: String?) {
    // A question with no buttons here is answered in muster: say so, and it is what to do, not what is missing.
    val d = s.v.top
    val there = d != null && s.plan.answers.isEmpty() && d.id.startsWith("ask:") && s.v.note?.takeIf { it.ask == d.answer?.ask } == null
    val label = s.words.text(if (there) R.string.widget_open_to_answer else R.string.widget_open_question)
    Column(GlanceModifier.fillMaxWidth()) {
        Spacer(GlanceModifier.height(Sizes.GAP.dp))
        Button(label, label, s.act.open(path), s.primary == Scene.Primary.OPEN, Tags.OPEN, GlanceModifier.fillMaxWidth())
    }
}

@Composable
private fun Card(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Top(s)
        if (s.plan.glimpse > 0) Glimpse(s)
        if (s.plan.numbers) {
            Row(GlanceModifier.fillMaxWidth().padding(top = Sizes.GAP.dp)) { Counts(s, GlanceModifier.defaultWeight(), others = 2) }
        }
        Spacer(GlanceModifier.defaultWeight())
        val more = s.v.unlisted.takeIf { it > 0 && s.v.top != null }
        Foot(s, beside = if (more != null) s.words.more(more) else if (s.plan.numbers) "" else s.words.counts(s.v), tap = s.act.open(if (more != null) s.needsYou else s.working))
    }
}

/** Who is working, and who finished last, one line each: what a card without a list does with its space. */
@Composable
private fun Glimpse(s: Scene) {
    val agents = s.v.summary?.agents.orEmpty()
    val last = agents.filter { it.state == AgentState.FINISHED }.maxByOrNull { it.since?.toEpochMilli() ?: 0 }
    val going = agents.filter { it.state != AgentState.FINISHED }
    val n = s.plan.glimpse.coerceAtMost(9)
    val shown = going.take(if (last == null || n < 2) n else n - 1).ifEmpty { listOfNotNull(last) }
    val rows = if (last != null && last !in shown && shown.size < n) shown + last else shown
    val high = WidgetPlan.glimpseRow(s.fit)
    var m = GlanceModifier.fillMaxWidth().padding(top = Sizes.GAP.dp)
    // A thing to tap is at least 48 dp high; below that the tap is the whole widget's.
    if (rows.size * high >= Sizes.TOUCH) m = m.onTap(s.act.open(s.working))
    Column(m) { rows.forEach { AgentRow(s, it, high, tap = false) } }
}

// --- large sizes --------------------------------------------------------------------

/** One element of a list: its height before it is stretched, and whether it may be. */
private class Item(val height: Float, val grows: Boolean, val draw: @Composable (Float) -> Unit)

/**
 * A list that scrolls. Its rows are stretched a little so that the last one in
 * view is whole, and keep their ends clear of the scroll bar.
 */
@Composable
private fun Rows(items: List<Item>, height: Float, modifier: GlanceModifier) {
    val more = WidgetPlan.stretch(items.map { it.height to it.grows }, height)
    LazyColumn(modifier) {
        items.forEach { i ->
            item { Box(GlanceModifier.fillMaxWidth().padding(end = SCROLL_BAR.dp)) { i.draw(i.height + if (i.grows) more else 0f) } }
        }
    }
}

private const val SCROLL_BAR = 8f

@Composable
private fun Large(s: Scene) {
    Column(GlanceModifier.fillMaxSize()) {
        Top(s)
        Rows(decisionItems(s) + goingItems(s) + finishedItems(s) + moreItem(s), s.plan.list, GlanceModifier.fillMaxWidth().defaultWeight().padding(top = Sizes.GAP.dp))
        Under(s)
    }
}

/** What needs you and what is done on the left, what goes on on the right. */
@Composable
private fun Wide(s: Scene) {
    Row(GlanceModifier.fillMaxSize()) {
        Column(GlanceModifier.defaultWeight().fillMaxHeight()) {
            Top(s)
            val left = decisionItems(s) + if (s.v.summary?.numbersOnly == true) emptyList() else finishedItems(s)
            if (left.isEmpty()) {
                Spacer(GlanceModifier.defaultWeight())
            } else {
                Rows(left, s.plan.list, GlanceModifier.fillMaxWidth().defaultWeight().padding(top = Sizes.GAP.dp))
            }
            Under(s)
        }
        Spacer(GlanceModifier.width(Sizes.COLUMN_GAP.dp))
        Rows(goingItems(s) + moreItem(s), s.height, GlanceModifier.defaultWeight().fillMaxHeight())
    }
}

/** Under a list, set off from it by a rule: the time, the chief, a new task, refresh. */
@Composable
private fun Under(s: Scene) {
    Column(GlanceModifier.fillMaxWidth()) {
        Spacer(GlanceModifier.fillMaxWidth().height(1.dp).background(R.color.widget_button))
        Spacer(GlanceModifier.height(4.dp))
        Foot(s)
        Row(GlanceModifier.fillMaxWidth().padding(top = Sizes.GAP.dp), verticalAlignment = Alignment.CenterVertically) {
            val chief = s.v.summary?.chief
            if (chief != null) {
                val n = chief.unread ?: 0
                val label = if (n > 0) s.words.text(R.string.widget_chief_new, n) else s.words.text(R.string.widget_chief)
                Button(label, label, s.act.open(chief.path), false, Tags.CHIEF, GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(Sizes.GAP.dp))
            }
            if (s.v.canMessage) {
                val label = s.words.text(R.string.widget_new_task)
                Button(label, label, s.act.newTask(), s.primary == Scene.Primary.TASK, Tags.NEW_TASK, GlanceModifier.defaultWeight())
            }
            if (chief == null && !s.v.canMessage) Spacer(GlanceModifier.defaultWeight())
            Box(
                GlanceModifier.size(Sizes.TOUCH.dp).semantics {
                    testTag = Tags.REFRESH
                    contentDescription = s.words.text(R.string.widget_refresh)
                }.onTap(s.act.refresh()),
                contentAlignment = Alignment.Center,
            ) {
                Image(ImageProvider(R.drawable.widget_ic_refresh), contentDescription = null, modifier = GlanceModifier.size(24.dp))
            }
        }
    }
}

/** The questions after the first. From 4x4 up the next one is there with its own words, not only its beginning. */
private fun decisionItems(s: Scene): List<Item> {
    val sum = s.v.summary ?: return emptyList()
    val tall = s.plan.shape == WidgetPlan.Shape.WIDE || s.plan.size.height.value >= 400
    val out = sum.decisions.drop(1).mapIndexed { i, d ->
        val waited = s.words.waited(s.v, d)
        val label = listOf(d.who, d.line).filter { it.isNotEmpty() }.joinToString(": ")
        val spoken = listOfNotNull(label, waited).joinToString(", ")
        if (i == 0 && tall && d.who.isNotEmpty() && d.line.isNotEmpty()) {
            val w = s.column - SCROLL_BAR - 16
            val lines = s.fit.lines(d.line, Sizes.BODY, w).coerceAtMost(2)
            fun height(why: Int) = maxOf(Sizes.TOUCH, s.fit.line(Sizes.BODY) + s.fit.block(lines, Sizes.BODY) + s.fit.block(why, Sizes.SMALL) + 12)
            // Why it is asked, only when the whole row is then still in view.
            val why = (d.context?.let { s.fit.lines(it, Sizes.SMALL, w).coerceAtMost(2) } ?: 0).let { if (height(it) <= s.plan.list) it else 0 }
            val high = height(why)
            Item(high, true) { h ->
                Row(GlanceModifier.fillMaxWidth().height(h.dp).spoken(spoken).onTap(s.act.open(d.path)), verticalAlignment = Alignment.CenterVertically) {
                    Dot(R.drawable.widget_dot_needs)
                    Column(GlanceModifier.defaultWeight()) {
                        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Words(d.who, s.main, GlanceModifier.defaultWeight(), bold = true)
                            if (waited != null) Words(waited, dim, GlanceModifier.padding(start = Sizes.GAP.dp), size = Sizes.SMALL)
                        }
                        Words(d.line, s.main, GlanceModifier.tag(Tags.NEXT), lines = lines)
                        if (why > 0) Words(d.context.orEmpty(), dim, size = Sizes.SMALL, lines = why)
                    }
                }
            }
        } else {
            Item(rowHeight(s), true) { h ->
                ListRow(s, R.drawable.widget_dot_needs, label, spoken, s.act.open(d.path), h) {
                    if (waited != null) Words(waited, dim, size = Sizes.SMALL)
                }
            }
        }
    }
    if (s.v.unlisted == 0 || s.v.top == null) return out
    return out + link(s, s.words.more(s.v.unlisted), s.needsYou)
}

private fun link(s: Scene, label: String, path: String) = Item(rowHeight(s), true) { h ->
    Row(GlanceModifier.fillMaxWidth().height(h.dp).onTap(s.act.open(path)), verticalAlignment = Alignment.CenterVertically) {
        Words(label, accent, size = Sizes.BUTTON, bold = true)
    }
}

private fun line(s: Scene, text: String, lines: Int = s.fit.lines(text, Sizes.SMALL, s.column - SCROLL_BAR)) =
    Item(s.fit.block(lines, Sizes.SMALL) + 4, false) { Words(text, dim, size = Sizes.SMALL, lines = lines) }

private fun heading(s: Scene, title: String) =
    Item(s.fit.line(Sizes.SMALL) + HEADING_GAP, false) { Words(title, dim, GlanceModifier.padding(top = HEADING_GAP.dp), size = Sizes.SMALL, bold = true) }

/** Above a heading: it belongs to what is under it, and none of its letters show at the edge of a list. */
private const val HEADING_GAP = 10f

/** Who is working or quiet; on a phone set to numbers only, the numbers and where to change that. */
private fun goingItems(s: Scene): List<Item> {
    val sum = s.v.summary ?: return emptyList()
    val c = sum.counts
    val out = mutableListOf<Item>()
    if (sum.partial) out += line(s, s.words.text(R.string.widget_partial))
    if (sum.numbersOnly) {
        val high = s.fit.line(Sizes.NUMBER) + s.fit.line(Sizes.SMALL) + Sizes.GAP
        out += Item(high, false) { h -> Row(GlanceModifier.fillMaxWidth().height(h.dp)) { Counts(s, GlanceModifier.defaultWeight(), others = 2) } }
        out += Item(maxOf(Sizes.TOUCH, 2 * s.fit.line(Sizes.SMALL) + 4), false) { h ->
            Row(GlanceModifier.fillMaxWidth().height(h.dp).onTap(s.act.open(s.settings)), verticalAlignment = Alignment.CenterVertically) {
                Words(s.words.text(R.string.widget_numbers_only), dim, GlanceModifier.defaultWeight(), size = Sizes.SMALL, lines = 2)
                Words(s.words.text(R.string.widget_change), accent, size = Sizes.BUTTON, bold = true)
            }
        }
        return out
    }
    val going = sum.agents.take(MAX_AGENT_ROWS).filter { it.state != AgentState.FINISHED }
    if (going.isNotEmpty()) {
        out += heading(
            s, listOfNotNull(title(s, c.working, AgentState.WORKING), title(s, c.quiet, AgentState.QUIET).takeIf { (c.quiet ?: 0) > 0 }).joinToString(" · "),
        )
        going.forEach { a -> out += Item(rowHeight(s), true) { h -> AgentRow(s, a, h) } }
    } else if (c.working == 0 && !s.v.uncertain) {
        out += line(s, s.words.text(R.string.widget_no_agents))
    }
    return out
}

private fun finishedItems(s: Scene): List<Item> {
    val sum = s.v.summary ?: return emptyList()
    val finished = sum.agents.take(MAX_AGENT_ROWS).filter { it.state == AgentState.FINISHED }
    if (finished.isEmpty()) return emptyList()
    return listOf(heading(s, s.words.finishedTitle(s.v))) + finished.map { a -> Item(rowHeight(s), true) { h -> AgentRow(s, a, h) } }
}

/** The one row for all the agents that are not listed. */
private fun moreItem(s: Scene): List<Item> {
    val sum = s.v.summary ?: return emptyList()
    val all = listOf(sum.counts.working, sum.counts.quiet, sum.counts.finished).sumOf { it ?: 0 }
    val shown = minOf(sum.agents.size, MAX_AGENT_ROWS)
    if (sum.agents.isEmpty() || (sum.agents.size <= shown && all <= shown)) return emptyList()
    return listOf(link(s, s.words.text(R.string.widget_more), s.working))
}

private fun title(s: Scene, n: Int?, state: AgentState): String = if (n == null) s.words.agentState(state) else s.words.text(R.string.widget_count_named, n, s.words.agentState(state))

private fun rowHeight(s: Scene) = maxOf(Sizes.TOUCH, s.fit.line(Sizes.BODY) + 8)

/** Two elements of the row it is in, not a row of its own: Android 11 would not centre that. */
@Composable
private fun Dot(@DrawableRes dot: Int) {
    Image(ImageProvider(dot), contentDescription = null, modifier = GlanceModifier.size(8.dp))
    Spacer(GlanceModifier.width(8.dp))
}

@Composable
private fun ListRow(s: Scene, @DrawableRes dot: Int, label: String, spoken: String, action: Action?, height: Float, end: @Composable () -> Unit) {
    Row(GlanceModifier.fillMaxWidth().height(height.dp).spoken(spoken).onTap(action), verticalAlignment = Alignment.CenterVertically) {
        Dot(dot)
        Words(label, s.main, GlanceModifier.defaultWeight())
        Spacer(GlanceModifier.width(8.dp))
        end()
    }
}

@Composable
private fun AgentRow(s: Scene, a: PhoneSummary.Agent, height: Float, tap: Boolean = true) {
    val since = a.since?.let(s.v::local)
    val state = s.words.agentState(a.state)
    val at = since?.let { s.words.clock(it, s.v.now) }
    val spoken = if (at == null) s.words.text(R.string.widget_agent_spoken, a.name, state) else s.words.text(R.string.widget_agent_spoken_since, a.name, state, at)
    val label = if (a.state == AgentState.QUIET) s.words.text(R.string.widget_quiet_mark, a.name) else a.name
    val dot = if (a.state == AgentState.WORKING && !s.v.uncertain) R.drawable.widget_dot_working else R.drawable.widget_dot_quiet
    // The name comes first: with large text the time gets shorter, then goes.
    val room = s.column * 0.45f
    fun fitting(vararg ways: String?) = ways.filterNotNull().firstOrNull { s.onOneLine(it, within = room) }
    ListRow(s, dot, label, spoken, if (tap) s.act.open(a.path) else null, height) {
        val gone = since?.let { (s.v.now - it).coerceAtLeast(0) }
        val said = when {
            since == null || gone == null -> null
            // Under its own heading the time says enough; among the others it says what happened.
            a.state == AgentState.FINISHED -> if (tap) fitting(at) else fitting(s.words.text(R.string.widget_finished_at, at!!), at)
            a.state == AgentState.QUIET -> fitting(s.words.ago(gone))
            // Not known to be running still: when it began, not a clock that goes on by itself.
            s.v.uncertain -> fitting(s.words.text(R.string.widget_since, at!!), at)
            !s.words.canRun -> fitting(s.words.ago(gone))
            else -> null
        }
        if (said != null) Words(said, dim, size = Sizes.SMALL)
        else if (gone != null && a.state == AgentState.WORKING && !s.v.uncertain && s.words.canRun) Running(gone)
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
