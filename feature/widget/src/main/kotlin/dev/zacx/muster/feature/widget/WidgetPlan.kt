package dev.zacx.muster.feature.widget

import android.content.Context
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.zacx.muster.core.model.PhoneSummary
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

/** Text sizes, sp, and the fixed measures, dp. */
internal object Sizes {
    const val BIG = 34f
    const val NUMBER = 26f
    const val BODY = 14f
    const val BUTTON = 13f
    const val SMALL = 12f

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
    const val COLUMN_GAP = 12f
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
    /** Agents in one line each, where there is room but no list. */
    val glimpse: Int = 0,
    /** The numbers of working and finished drawn large, where there are no names to show. */
    val numbers: Boolean = false,
    /** How far the text had to give way: 0 as designed, then smaller. */
    val level: Int = 0,
    val note: Note = Note.NONE,
    val noteLines: Int = 0,
    /** The height the list has, dp. */
    val list: Float = 0f,
) {
    /** The sizes of the approved design, plus one line for a very low cell. */
    enum class Shape { LINE, SMALL, SQUARE, STRIP, CARD, LIST, WIDE }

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
        val CARD_LOW = DpSize(240.dp, 150.dp) // 4x2 where cells are low
        val CARD = DpSize(240.dp, 200.dp) // 4x2: 276x220
        val LIST = DpSize(240.dp, 300.dp) // 4x3: 276x338
        val TALL = DpSize(240.dp, 430.dp) // 4x4: 276x456, and every taller one
        val WIDE = DpSize(480.dp, 300.dp) // a tablet, an unfolded phone

        val SIZES = setOf(LINE, SMALL, SQUARE, STRIP, CARD_LOW, CARD, LIST, TALL, WIDE)

        /** Kept free at the bottom of a real size, dp. A list gets it back: it is where the list ends that must be right. */
        private const val RESERVE = 6f

        /** From this height on a widget says more about its questions, not only about more of them. */
        private const val TALL_FROM = 400f

        fun shapeOf(size: DpSize): Shape {
            val w = size.width.value
            val h = size.height.value
            return when {
                h < 80 -> Shape.LINE
                w < 230 -> if (h < 160) Shape.SMALL else Shape.SQUARE
                h < 140 -> Shape.STRIP
                h < 290 -> Shape.CARD
                w < 470 -> Shape.LIST
                else -> Shape.WIDE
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
                Shape.CARD -> card(shape, w, h, view, fit, words, tall = false)
                Shape.LIST -> card(shape, w, h, view, fit, words, tall = size.height.value >= TALL_FROM).let { it.copy(list = it.list + reserve) }
                Shape.WIDE -> card(shape, (w - Sizes.COLUMN_GAP) / 2, h, view, fit, words, tall = true).let { it.copy(list = it.list + reserve) }
            }.copy(size = size)
        }

        /** Above and below the content. */
        internal fun padding(shape: Shape): Float = when (shape) {
            Shape.LINE -> Sizes.PAD_LINE
            Shape.SMALL, Shape.STRIP -> Sizes.PAD_LOW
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

        /**
         * The question and what can be done about it, and what else there is
         * room for. 🔴 Answer buttons are drawn only when the WHOLE question
         * is, and all of its options: nobody answers a question they could not
         * read. Then, in this order: what became of the last answer, who asks,
         * why, "Open", and the agents.
         */
        private fun card(shape: Shape, w: Float, h: Float, v: WidgetView, fit: TextFit, words: WidgetWords, tall: Boolean): WidgetPlan {
            val list = shape != Shape.CARD
            val body = fit.line(Sizes.BODY)
            val small = fit.line(Sizes.SMALL)
            val button = button(fit) + Sizes.GAP
            // Under a list: a rule, the time, the buttons. It may not go below a row and a piece of the next.
            val under = foot(fit) + if (list) button + 1f else 0f
            val room = h - under
            val decisions = v.summary?.decisions?.size ?: 0
            val lists = shape == Shape.LIST || decisions > 1 || v.unlisted > 0 || finished(v) > 0
            val keep = if (list && lists) minOf(Sizes.MIN_LIST, room / 2) + Sizes.GAP else 0f
            var left = room - keep
            val start = left
            fun done(p: WidgetPlan): WidgetPlan {
                if (list) return p.copy(list = keep + left - Sizes.GAP)
                val row = glimpseRow(fit)
                val n = ((left - Sizes.GAP) / row).toInt().coerceAtLeast(0)
                val names = v.summary?.agents?.isNotEmpty() == true
                return if (names) p.copy(glimpse = n) else p.copy(numbers = v.top == null && left - Sizes.GAP >= fit.line(Sizes.NUMBER) + small)
            }

            val top = v.top
            if (top == null) {
                left -= headline(v, w, fit, words)
                val count = v.headline is WidgetView.Headline.Count
                if (count && v.summary?.numbersOnly != true) left -= small
                val open = count && left >= button
                if (open) left -= button
                return done(WidgetPlan(shape, open = open))
            }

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
                    plan = WidgetPlan(shape, questionLines = want, answers = rows, note = note, noteLines = n)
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
                plan = WidgetPlan(shape, questionLines = lines, whole = lines == want, open = open, note = note, noteLines = n)
            }
            var p = plan!!
            if (top.who.isNotEmpty() && top.line.isNotEmpty() && left >= body + Sizes.GAP / 2) {
                left -= body + Sizes.GAP / 2
                p = p.copy(header = true)
            }
            val why = lines(top.context)
            if (why > 0) {
                val can = fitting(why, Sizes.SMALL, left - Sizes.GAP / 2)
                // From 4x4 up as much of it as there is room for; below only the whole of it.
                val n = if (why <= can) why else if (tall) can else 0
                if (n > 0) left -= tall(n)
                p = p.copy(contextLines = n)
            }
            if (!list && !p.open && left >= button) {
                left -= button
                p = p.copy(open = true)
            }
            return done(p)
        }

        private fun finished(v: WidgetView) = v.summary?.agents?.count { it.state == PhoneSummary.AgentState.FINISHED } ?: 0

        /** An agent in one line, in a card without a list. */
        fun glimpseRow(fit: TextFit): Float = fit.line(Sizes.BODY) + 4f

        /** An answer already on its way, or already settled, is not offered again. */
        fun canAnswer(v: WidgetView): Boolean {
            val a = v.top?.answer ?: return false
            val note = v.note?.takeIf { it.ask == a.ask }
            return v.canAnswer && (note == null || note.state == AnswerNote.State.FAILED)
        }

        /** A button's height: 48 dp, more when two lines at this font size need it. */
        fun button(fit: TextFit): Float = maxOf(Sizes.TOUCH, ceil(2 * fit.line(Sizes.BUTTON) + 6))

        /** Two buttons side by side when both labels fit there in two lines, else one below the other; none when a label fits neither way. */
        fun rows(options: List<String>, w: Float, fit: TextFit): List<List<Int>> {
            if (options.any { fit.lines(it, Sizes.BUTTON, w - 2 * Sizes.BUTTON_PAD, bold = true) > 2 }) return emptyList()
            val half = (w - Sizes.GAP) / 2 - 2 * Sizes.BUTTON_PAD
            val pairs = options.all { fit.lines(it, Sizes.BUTTON, half, bold = true) <= 2 }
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
