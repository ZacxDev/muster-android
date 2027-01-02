package dev.zacx.muster.feature.widget

import android.content.Context
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/** How tall text is on this phone, at its font size setting. All in dp. */
interface TextFit {
    fun line(sp: Float): Float

    fun lines(text: String, sp: Float, width: Float, bold: Boolean = false): Int

    /** [lines] lines of one text, which stand closer together than as many texts under each other. */
    fun block(lines: Int, sp: Float): Float

    /** [text] on one line. */
    fun width(text: String, sp: Float, bold: Boolean = false): Float
}

/** Measured with the phone's own font and font scale, as the launcher will lay it out. */
class AndroidTextFit(context: Context) : TextFit {
    private val dm = context.resources.displayMetrics

    override fun line(sp: Float): Float = layout("Ag", sp, 10_000f, false).height / dm.density

    override fun block(lines: Int, sp: Float): Float =
        if (lines <= 0) 0f else layout(List(lines) { "Ag" }.joinToString("\n"), sp, 10_000f, false).height / dm.density

    override fun lines(text: String, sp: Float, width: Float, bold: Boolean): Int = layout(text, sp, width, bold).lineCount

    override fun width(text: String, sp: Float, bold: Boolean): Float = ceil(paint(sp, bold).measureText(text) / dm.density)

    private fun paint(sp: Float, bold: Boolean) = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun layout(text: String, sp: Float, width: Float, bold: Boolean): StaticLayout {
        return StaticLayout.Builder.obtain(text, 0, text.length, paint(sp, bold), (width * dm.density).toInt().coerceAtLeast(1))
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY).build()
    }
}

/**
 * Text sizes, sp, and the fixed measures, dp. muster's own: its type scale is
 * Tailwind's (text-sm 14, text-xs 12, and text-[11px] in a badge), its spacing
 * steps of 4, its least target 44 (Android asks for 48).
 */
internal object Sizes {
    const val BIG = 34f
    const val NUMBER = 26f

    /** text-sm: a row's title, a question, a button. */
    const val BODY = 14f

    /** text-xs: what stands under a title. */
    const val SMALL = 12f

    /** text-[11px]: a count (internal/ui/nav_tabs.go, navTabCount), and a tab's name where 12 is too wide. */
    const val BADGE = 11f

    const val PAD = 12f

    /** Above and below, where the widget is one cell high. */
    const val PAD_LOW = 8f

    /** The same, on the single line. */
    const val PAD_LINE = 2f
    const val GAP = 6f
    const val TOUCH = 48f

    /** Inside a button, left and right. */
    const val BUTTON_PAD = 8f

    /** The least a list is worth showing: one row and a piece of the next. */
    const val MIN_LIST = 72f

    /** An icon: h-5 w-5. */
    const val ICON = 20f

    /** Left and right of the row of tabs, and the line under it. */
    const val BAR_PAD = 4f
    const val RULE = 1f

    /** More room over the icons than under the names: a launcher rounds the corners they stand between. */
    const val BAR_TOP = 4f

    /** Free under everything in a widget with tabs: the card's round corners. */
    const val BOTTOM = 4f

    /** Inside a card, and from the widget's edge to it. */
    const val PANEL_PAD = 10f
    const val PANEL_MARGIN = 8f

    /** A line of the overview is no higher than this, however much room there is. */
    const val LINE_MOST = 64f
}

/** What fits, worked out before anything is drawn. Every shape has room for the time set aside first: none is ever drawn without it. */
internal data class WidgetPlan(
    val shape: Shape,
    /** The size it is planned for, dp. */
    val size: DpSize = DpSize.Zero,
    /** The question's lines; it is shown whole when [whole]. */
    val questionLines: Int = 0,
    val whole: Boolean = true,
    /** Lines of the reason the agent gave, 0: not shown here (the confirmation always shows all of it). */
    val contextLines: Int = 0,
    /** The options, in the rows they are drawn in; empty: no answer buttons. */
    val answers: List<List<Int>> = emptyList(),
    val header: Boolean = false,
    val open: Boolean = false,
    val waited: Boolean = false,
    /** Lines of "5 working", "3 finished" under a small widget's question. */
    val countLines: Int = 0,
    /** How far the text had to give way: 0 as designed, then smaller. */
    val level: Int = 0,
    val note: Note = Note.NONE,
    val noteLines: Int = 0,
    /** The height the list has, dp. */
    val list: Float = 0f,
    /** The row of tabs: its height, and the size of their names, sp; 0: icons alone. */
    val bar: Float = 0f,
    val label: Float = 0f,
    /** The height of the heading over a tab's rows; 0: no room for one, and the time stands under them. */
    val head: Float = 0f,
    /** What is left for the tab itself, dp. */
    val body: Float = 0f,
    /** Rows say a second thing under the first. */
    val twoLine: Boolean = true,
    /** The overview as four tiles, two by two. */
    val grid: Boolean = false,
    /** The height of one of the overview's four lines; 0: they scroll. */
    val lineHeight: Float = 0f,
    /** The overview has room for a New task button of its own. */
    val newTask: Boolean = false,
    /** The first question stands over the others with all that can be done about it; else it is one of the rows. */
    val panel: Boolean = false,
) {
    /** What is too small for tabs, each with one thing to say, and the one shape that has them. */
    enum class Shape { LINE, SMALL, SQUARE, STRIP, TABS }

    /** What is said of an answer: all of it, or that it was not sent and what to do, for buttons that are there and for none. */
    enum class Note { NONE, FULL, AGAIN, OPEN }

    companion object {
        /**
         * The layouts the widget sends; the launcher shows the one that fits
         * best. Each is planned for the size the launcher says the widget
         * really has ([actual]), and these are what it is planned for when the
         * launcher does not say. Each is under a Pixel's cell in portrait,
         * (73n-16) x (118m-16) dp: a launcher may add its own margin, and one
         * that is a little too small would fall back to a much smaller layout.
         */
        val LINE = DpSize(110.dp, 40.dp)
        val SMALL = DpSize(110.dp, 84.dp) // 2x1: 130x102
        val SQUARE = DpSize(110.dp, 170.dp) // 2x2: 130x220
        val STRIP = DpSize(240.dp, 84.dp) // 4x1: 276x102
        val CARD_LOW = DpSize(240.dp, 150.dp) // 4x2 where cells are low: the smallest with tabs
        val CARD = DpSize(240.dp, 200.dp) // 4x2: 276x220, and 375x208 on a Galaxy S21
        val LIST = DpSize(240.dp, 300.dp) // 4x3: 276x338
        val TALL = DpSize(240.dp, 430.dp) // 4x4: 276x456 (375x439), and every taller one

        val SIZES = setOf(LINE, SMALL, SQUARE, STRIP, CARD_LOW, CARD, LIST, TALL)

        /** Kept free at the bottom of a real size, dp. A list gets it back: it is where the list ends that must be right. */
        private const val RESERVE = 6f

        /** An icon over a name at normal text, dp. */
        private const val NORMAL_BAR = 38f

        /** The row of tabs is this much higher where there is a heading too, dp. */
        private const val BAR_MORE = 4f

        /** From this height on a widget says more about its questions, not only about more of them. */
        private const val TALL_FROM = 400f

        fun shapeOf(size: DpSize): Shape {
            val w = size.width.value
            val h = size.height.value
            return when {
                h < 80 -> Shape.LINE
                w < 230 -> if (h < 160) Shape.SMALL else Shape.SQUARE
                h < 140 -> Shape.STRIP
                else -> Shape.TABS
            }
        }

        /** Of [SIZES], the one the launcher shows in a widget of [real]: the nearest that fits, as RemoteViews picks it. */
        fun shownIn(real: DpSize): DpSize {
            fun away(s: DpSize) = (real.width - s.width).value.let { it * it } + (real.height - s.height).value.let { it * it }
            return SIZES.filter { it.width <= real.width + 1.dp && it.height <= real.height + 1.dp }.minByOrNull(::away)
                ?: SIZES.minBy { it.width.value * it.height.value }
        }

        /**
         * What layout [layout] is really shown at, given the [sizes] the
         * launcher reports: the smallest of those that show it, a little less
         * in height for launchers that round up. Never less than [layout].
         */
        fun actual(layout: DpSize, sizes: List<DpSize>): DpSize {
            val shown = sizes.filter { shownIn(it) == layout }
            if (shown.isEmpty()) return layout
            return DpSize(
                maxOf(layout.width, shown.minOf { it.width }),
                maxOf(layout.height, shown.minOf { it.height } - RESERVE.dp),
            )
        }

        fun of(layout: DpSize, view: WidgetView, fit: TextFit, words: WidgetWords): WidgetPlan {
            val shape = shapeOf(layout)
            val size = actual(layout, view.sizes)
            val w = size.width.value - 2 * Sizes.PAD
            val h = size.height.value - 2 * padding(shape)
            if (view.state != WidgetView.State.READY) return WidgetPlan(shape, size)
            val reserve = if (size.height > layout.height) RESERVE else 0f
            return when (shape) {
                Shape.LINE -> WidgetPlan(shape, level = if (2 * fit.line(Sizes.SMALL) <= h) 0 else 1)
                Shape.SMALL -> WidgetPlan(shape, level = if (h - fit.line(Sizes.SMALL) >= fit.line(Sizes.BODY)) 0 else 1)
                Shape.STRIP -> strip(shape, h, fit)
                Shape.SQUARE -> square(shape, w, h, view, fit, words)
                Shape.TABS -> tabs(size.width.value, h, view, fit, words).let { it.copy(list = it.list + reserve) }
            }.copy(size = size)
        }

        /** Above and below the content. */
        internal fun padding(shape: Shape): Float = when (shape) {
            Shape.LINE -> Sizes.PAD_LINE
            Shape.SMALL, Shape.STRIP -> Sizes.PAD_LOW
            Shape.TABS -> 0f // the row of tabs goes from edge to edge
            else -> Sizes.PAD
        }

        /** The time under everything else. */
        private fun foot(fit: TextFit) = fit.line(Sizes.SMALL) + 4f

        /** The numbers, their words and the time: large, then small, then as a sentence over the time. */
        private fun strip(shape: Shape, h: Float, fit: TextFit): WidgetPlan {
            val two = 2 * fit.line(Sizes.SMALL)
            return WidgetPlan(shape, level = if (fit.line(Sizes.NUMBER) + two <= h) 0 else if (fit.line(Sizes.BODY) + two <= h) 1 else 2)
        }

        private fun square(shape: Shape, w: Float, h: Float, v: WidgetView, fit: TextFit, words: WidgetWords): WidgetPlan {
            val body = fit.line(Sizes.BODY)
            val small = fit.line(Sizes.SMALL)
            var left = h - foot(fit) - headline(v, w, fit, words)
            val top = v.top
            val counts = words.countLines(v).size
            if (top == null) return WidgetPlan(shape, countLines = ((left - Sizes.GAP) / small).toInt().coerceIn(0, counts))
            // First the question itself, then who asks, then how long it has waited, then what else goes on.
            val want = fit.lines(top.line.ifEmpty { top.who }, Sizes.BODY, w).coerceAtLeast(1)
            val header = top.who.isNotEmpty() && top.line.isNotEmpty() && left - body >= minOf(want, 2) * body
            if (header) left -= body
            val lines = (left / body).toInt().coerceIn(1, want)
            left -= lines * body
            val waited = top.since != null && left >= small
            if (waited) left -= small
            return WidgetPlan(
                shape, questionLines = lines, whole = lines == want, header = header, waited = waited,
                countLines = ((left - Sizes.GAP) / small).toInt().coerceIn(0, counts),
            )
        }

        /** The height of what is said about "does anything need me?". */
        private fun headline(v: WidgetView, w: Float, fit: TextFit, words: WidgetWords): Float = when (v.headline) {
            is WidgetView.Headline.Count, WidgetView.Headline.Unknown -> maxOf(fit.line(Sizes.BIG), if (w < 120) 2 * fit.line(Sizes.BODY) else 0f)
            else -> fit.block(fit.lines(words.headline(v), Sizes.BODY, w, bold = true).coerceAtMost(2), Sizes.BODY)
        }

        /** A row of a list: its title and the line under it, or the title alone. */
        fun row(fit: TextFit, twoLine: Boolean): Float = maxOf(Sizes.TOUCH, fit.line(Sizes.BODY) + if (twoLine) fit.line(Sizes.SMALL) + 12f else 8f)

        /** The row of tabs, the heading or the time, and what the tab that is open has left. */
        private fun tabs(w: Float, h: Float, v: WidgetView, fit: TextFit, words: WidgetWords): WidgetPlan {
            val cell = (w - 2 * Sizes.BAR_PAD) / WidgetTab.entries.size
            val label = listOf(Sizes.SMALL, Sizes.BADGE).firstOrNull { sp -> WidgetTab.entries.all { fit.width(words.tab(it), sp, bold = true) <= cell - 4 } } ?: 0f
            // With very large text a count is higher than the icon beside it.
            val content = maxOf(Sizes.ICON, fit.line(Sizes.BADGE) + 2f) + fit.line(maxOf(label, Sizes.BADGE))
            // Android 11 draws these letters higher than they measure, by more the larger they are: nothing at normal text, and up to 7 dp at the largest.
            val air = ((content - NORMAL_BAR) * 0.25f).coerceAtLeast(0f)
            val low = maxOf(Sizes.TOUCH, content + 4f + air) + Sizes.BAR_TOP
            val head = maxOf(Sizes.TOUCH, fit.line(Sizes.BODY) + fit.line(Sizes.SMALL) + 8f)
            val full = h - low - BAR_MORE - Sizes.RULE - Sizes.BOTTOM - head >= 3 * row(fit, true)
            val bar = if (full) low + BAR_MORE else low
            val over = h - bar - Sizes.RULE - Sizes.BOTTOM
            val body = over - if (full) head else foot(fit)
            val base = WidgetPlan(
                Shape.TABS, bar = bar, label = label, head = if (full) head else 0f, body = body, list = body, twoLine = body >= row(fit, true),
            )
            return when (v.tab) {
                WidgetTab.OVERVIEW -> overview(base, w, v, fit, words)
                WidgetTab.ASKS -> asks(base, w, v, fit, words, tall = h >= TALL_FROM)
                else -> base
            }
        }

        /** The words' width in one of four tiles, beside its icon. */
        fun tile(w: Float): Float = (w - 2 * Sizes.PANEL_MARGIN - Sizes.GAP) / 2 - 2 * Sizes.PANEL_PAD - Sizes.ICON - Sizes.GAP

        private fun overview(base: WidgetPlan, w: Float, v: WidgetView, fit: TextFit, words: WidgetWords): WidgetPlan {
            val two = fit.line(Sizes.BODY) + fit.line(Sizes.SMALL)
            if (base.head == 0f) {
                val high = (base.body - 2 * Sizes.GAP) / 2
                val says = Overview.of(v, words) { fit.width(it, Sizes.BODY, bold = true) <= tile(w) }
                return base.copy(grid = high >= maxOf(Sizes.TOUCH, two + 10f) && says.all { it.fits })
            }
            val each = (base.body - button(fit) - 3 * Sizes.GAP) / 4
            if (v.canMessage && each >= maxOf(Sizes.TOUCH, two + 14f)) return base.copy(newTask = true, lineHeight = minOf(each, Sizes.LINE_MOST))
            val high = base.body / 4
            return base.copy(lineHeight = if (high >= row(fit, false)) minOf(high, Sizes.LINE_MOST) else 0f)
        }

        /**
         * The first question on a card of its own, with its answers, over the
         * others. Where that is too high for the widget (two cells) or there is
         * nothing to answer it with here, every question is a row, and none
         * hides the others.
         */
        private fun asks(base: WidgetPlan, w: Float, v: WidgetView, fit: TextFit, words: WidgetWords, tall: Boolean): WidgetPlan {
            if (v.top == null) return base
            val list = base.head > 0f
            // Over the card a gap, and under it one to the list. With no list the time stands there, which has its own air.
            val room = base.body - 2 * Sizes.PANEL_PAD - Sizes.GAP - if (list) Sizes.GAP else 0f
            val others = (v.summary?.decisions?.size ?: 0) > 1 || v.unlisted > 0
            val p = card(base, w - 2 * (Sizes.PANEL_MARGIN + Sizes.PANEL_PAD), room, v, fit, words, list && others, tall)
            return if (p.answers.isNotEmpty() || (list && tall)) p.copy(panel = true) else base
        }

        /**
         * The question and what can be done about it, in [h] dp less what the
         * others need under it ([list]). 🔴 Answer buttons are drawn only when
         * the WHOLE question is, and all of its options: nobody answers a
         * question they could not read. Then, in this order: what became of the
         * last answer, who asks, why, and "Open".
         */
        private fun card(base: WidgetPlan, w: Float, h: Float, v: WidgetView, fit: TextFit, words: WidgetWords, list: Boolean, tall: Boolean): WidgetPlan {
            val body = fit.line(Sizes.BODY)
            val button = button(fit) + Sizes.GAP
            val keep = if (list) minOf(maxOf(Sizes.MIN_LIST, row(fit, base.twoLine)), h / 2) else 0f
            var left = h - keep
            fun done(p: WidgetPlan) = p.copy(list = keep + left)

            val top = v.top!!
            val want = fit.lines(top.line.ifEmpty { top.who }, Sizes.BODY, w).coerceAtLeast(1)
            val rows = if (canAnswer(v)) rows(top.answer!!.options, w, fit) else emptyList()
            val said = v.note?.takeIf { it.ask == top.answer?.ask }
            val full = said?.let(words::note)
            val failed = said?.state == AnswerNote.State.FAILED
            fun lines(s: String?) = s?.let { fit.lines(it, Sizes.SMALL, w) } ?: 0
            fun tall(lines: Int) = if (lines > 0) fit.block(lines, Sizes.SMALL) + Sizes.GAP / 2 else 0f

            /** How many of [most] lines have room in [height]. */
            fun fitting(most: Int, sp: Float, height: Float) = (most downTo 1).firstOrNull { fit.block(it, sp) <= height } ?: 0

            var plan: WidgetPlan? = null
            if (rows.isNotEmpty()) {
                // The buttons stay while anything at all can be said beside them: a note that tells to tap again needs them.
                val ways = if (failed) {
                    listOf(Note.FULL to lines(full), Note.AGAIN to lines(words.text(R.string.widget_not_sent_again)))
                } else {
                    listOf((if (full == null) Note.NONE else Note.FULL) to lines(full))
                }
                val asked = fit.block(want, Sizes.BODY) + rows.size * button
                ways.firstOrNull { asked + tall(it.second) <= left }?.let { (note, n) ->
                    left -= asked + tall(n)
                    plan = base.copy(questionLines = want, answers = rows, note = note, noteLines = n)
                }
            }
            if (plan == null) {
                // No answers here: read as much as fits, and open it.
                val note = if (failed) Note.OPEN else if (full == null) Note.NONE else Note.FULL
                val n = lines(if (failed) words.text(R.string.widget_not_sent_open) else full).coerceAtMost(3)
                left -= tall(n)
                val open = left >= body + button
                if (open) left -= button
                val lines = fitting(want, Sizes.BODY, left).coerceAtLeast(1)
                left -= fit.block(lines, Sizes.BODY)
                plan = base.copy(questionLines = lines, whole = lines == want, open = open, note = note, noteLines = n)
            }
            var p = plan!!
            if (top.who.isNotEmpty() && top.line.isNotEmpty() && left >= body + Sizes.GAP / 2) {
                left -= body + Sizes.GAP / 2
                p = p.copy(header = true)
            }
            val why = lines(top.context)
            if (why > 0) {
                val can = fitting(why, Sizes.SMALL, left - Sizes.GAP / 2)
                // In a tall widget as much of it as there is room for; else only the whole of it.
                val n = if (why <= can) why else if (tall) can else 0
                if (n > 0) left -= tall(n)
                p = p.copy(contextLines = n)
            }
            return done(p)
        }

        /** An answer already on its way, or already settled, is not offered again. */
        fun canAnswer(v: WidgetView): Boolean {
            val a = v.top?.answer ?: return false
            val note = v.note?.takeIf { it.ask == a.ask }
            return v.canAnswer && (note == null || note.state == AnswerNote.State.FAILED)
        }

        /** A button's height: 48 dp, more when two lines at this font size need it. */
        fun button(fit: TextFit): Float = maxOf(Sizes.TOUCH, ceil(2 * fit.line(Sizes.BODY) + 6))

        /** Two buttons side by side when both labels fit there in two lines, else one below the other; none when a label fits neither way. */
        fun rows(options: List<String>, w: Float, fit: TextFit): List<List<Int>> {
            if (options.any { fit.lines(it, Sizes.BODY, w - 2 * Sizes.BUTTON_PAD, bold = true) > 2 }) return emptyList()
            val half = (w - Sizes.GAP) / 2 - 2 * Sizes.BUTTON_PAD
            val pairs = options.all { fit.lines(it, Sizes.BODY, half, bold = true) <= 2 }
            return options.indices.toList().chunked(if (pairs) 2 else 1)
        }

        /**
         * How much taller each row of a list is drawn so that none is cut in
         * half at its lower edge: [rows] are the heights in order with whether
         * each may grow, [height] is the list's. 0 when everything fits, or
         * what would be cut is only the space around the next text.
         */
        fun stretch(rows: List<Pair<Float, Boolean>>, height: Float): Float {
            var used = 0f
            var n = 0
            while (n < rows.size && used + rows[n].first <= height) used += rows[n++].first
            if (n == rows.size) return 0f
            // A heading (which does not grow) with nothing under it is not the last thing to see.
            while (n > 0 && !rows[n - 1].second) used -= rows[--n].first
            val grow = rows.take(n).count { it.second }
            return if (grow == 0) 0f else (height - used) / grow
        }
    }
}
