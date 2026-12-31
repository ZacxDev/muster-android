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

    /** [text] on one line. */
    fun width(text: String, sp: Float, bold: Boolean = false): Float
}

/** Measured with the phone's own font and font scale, as the launcher will lay it out. */
class AndroidTextFit(context: Context) : TextFit {
    private val dm = context.resources.displayMetrics

    override fun line(sp: Float): Float = layout("Ag", sp, 10_000f, false).height / dm.density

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

/** What fits, worked out before anything is drawn. */
data class WidgetPlan(
    val shape: Shape,
    /** The question's lines; it is shown whole when [whole]. */
    val questionLines: Int = 0,
    val whole: Boolean = true,
    /** The options, in the rows they are drawn in; empty: no answer buttons. */
    val answers: List<List<Int>> = emptyList(),
    val header: Boolean = false,
    val open: Boolean = false,
    /** "5 working · 3 finished" beside the time. */
    val counts: Boolean = false,
    val updated: Boolean = false,
    /** The big number shrinks to a line of text, to leave room for the time. */
    val compact: Boolean = false,
    /** Lines of the note (why an answer was not sent), 0: none. */
    val noteLines: Int = 0,
) {
    /** The sizes of the approved design, plus one line for a very low cell. */
    enum class Shape { LINE, SMALL, SQUARE, STRIP, CARD, LIST, WIDE }

    companion object {
        /**
         * The sizes the widget is drawn at; the launcher shows the largest that
         * fits. Each is under a Pixel's cell in portrait, (73n-16) x (118m-16)
         * dp, by at least another 16 dp each way: a launcher may add its own
         * margin, and one that is a little too small would fall back to a much
         * smaller layout. Few on purpose: every one is sent to the launcher
         * each time.
         */
        val LINE = DpSize(110.dp, 40.dp)
        val SMALL = DpSize(110.dp, 84.dp) // 2x1: 130x102
        val SQUARE = DpSize(110.dp, 170.dp) // 2x2: 130x220
        val SQUARE_HIGH = DpSize(110.dp, 196.dp) // the same, with room for one more line
        val STRIP = DpSize(240.dp, 84.dp) // 4x1: 276x102
        val CARD_LOW = DpSize(240.dp, 150.dp) // 4x2 where cells are low
        val CARD = DpSize(240.dp, 214.dp) // 4x2: 276x220, whole; "Open" needs this height, and CARD_LOW is close below
        val LIST = DpSize(240.dp, 300.dp) // 4x3: 276x338
        val TALL = DpSize(240.dp, 430.dp) // 4x4: 276x456, and every taller one
        val WIDE = DpSize(480.dp, 300.dp) // a tablet, an unfolded phone

        val SIZES = setOf(LINE, SMALL, SQUARE, SQUARE_HIGH, STRIP, CARD_LOW, CARD, LIST, TALL, WIDE)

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

        fun of(size: DpSize, view: WidgetView, fit: TextFit, note: String? = null): WidgetPlan {
            val shape = shapeOf(size)
            val w = size.width.value - 2 * Sizes.PAD
            val h = size.height.value - 2 * padding(shape)
            return when (shape) {
                Shape.LINE -> WidgetPlan(shape)
                Shape.SMALL -> small(shape, w, h, view, fit)
                Shape.STRIP -> strip(shape, h, view, fit)
                Shape.SQUARE -> square(shape, w, h, view, fit)
                Shape.CARD -> card(shape, w, h, view, fit, note, footer = 0f)
                Shape.LIST -> card(shape, w, h - Sizes.MIN_LIST - Sizes.GAP, view, fit, note, footer = footer(view))
                Shape.WIDE -> card(shape, (w - Sizes.COLUMN_GAP) / 2, h - (if ((view.summary?.decisions?.size ?: 0) > 1) Sizes.MIN_LIST + Sizes.GAP else 0f), view, fit, note, footer = footer(view))
            }
        }

        /** Above and below the content. */
        internal fun padding(shape: Shape): Float = when (shape) {
            Shape.LINE -> Sizes.PAD_LINE
            Shape.SMALL, Shape.STRIP -> Sizes.PAD_LOW
            else -> Sizes.PAD
        }

        /** Something must say how old this is. */
        private fun mustSayAge(v: WidgetView) = v.uncertain

        private fun footer(v: WidgetView): Float =
            if (v.state == WidgetView.State.READY) Sizes.TOUCH + Sizes.GAP else 0f

        private fun small(shape: Shape, w: Float, h: Float, v: WidgetView, fit: TextFit): WidgetPlan {
            val time = fit.line(Sizes.SMALL)
            val head = when (v.headline) {
                is WidgetView.Headline.Count -> maxOf(fit.line(Sizes.BIG), 2 * fit.line(Sizes.BODY))
                else -> 2 * fit.line(Sizes.BODY)
            }
            // One line for the number and its word, when both fit beside each other.
            val low = if (v.headline is WidgetView.Headline.Count) fit.line(Sizes.BIG) else head
            return when {
                head + time <= h || (low + time <= h && w >= 90 && fit.line(Sizes.BODY) < 24) -> WidgetPlan(shape, updated = true)
                mustSayAge(v) -> WidgetPlan(shape, updated = true, compact = true)
                else -> WidgetPlan(shape)
            }
        }

        private fun strip(shape: Shape, h: Float, v: WidgetView, fit: TextFit): WidgetPlan {
            val numbers = fit.line(Sizes.NUMBER) + fit.line(Sizes.SMALL)
            return when {
                numbers + fit.line(Sizes.SMALL) <= h -> WidgetPlan(shape, updated = true)
                mustSayAge(v) -> WidgetPlan(shape, updated = true, compact = true)
                else -> WidgetPlan(shape, compact = numbers > h)
            }
        }

        private fun square(shape: Shape, w: Float, h: Float, v: WidgetView, fit: TextFit): WidgetPlan {
            val top = v.top
            val head = fit.line(Sizes.BIG)
            val body = fit.line(Sizes.BODY)
            val small = fit.line(Sizes.SMALL)
            if (top == null) return WidgetPlan(shape, updated = true, counts = head + 2 * body + 3 * small + Sizes.GAP <= h)
            var left = h - head - small - Sizes.GAP
            var plan = WidgetPlan(shape, updated = true)
            // First the question itself, then who asks, then how long it has waited.
            val want = fit.lines(top.line, Sizes.BODY, w).coerceAtLeast(1)
            val header = left - body >= 2 * body && top.who.isNotEmpty()
            if (header) left -= body
            val lines = (left / body).toInt().coerceIn(1, want)
            left -= lines * body
            plan = plan.copy(header = header, questionLines = lines, whole = lines == want)
            return plan.copy(counts = left >= small)
        }

        /**
         * The question and what can be done about it. What gives way first when
         * space is short: "Open", the counts, who asks, and the time (which
         * stays when what is shown is no longer certain). 🔴 Answer buttons are
         * drawn only when the WHOLE question is, and all of its options:
         * nobody answers a question they could not read.
         */
        private fun card(shape: Shape, w: Float, h: Float, v: WidgetView, fit: TextFit, note: String?, footer: Float): WidgetPlan {
            val body = fit.line(Sizes.BODY)
            val small = fit.line(Sizes.SMALL)
            val button = button(fit)
            val keepAge = mustSayAge(v)
            var left = h - footer
            val age = small + 4f
            // Who asks, and the space drawn under it.
            val head = body + Sizes.GAP / 2
            val top = v.top
            if (top == null) return WidgetPlan(shape, updated = true, counts = true, open = left >= 2 * body + button + age + Sizes.GAP)
            val noteLines = note?.let { fit.lines(it, Sizes.SMALL, w).coerceAtMost(3) } ?: 0
            left -= noteLines * small + (if (noteLines > 0) Sizes.GAP else 0f)
            // The time that must be there is set aside before anything else.
            if (keepAge) left -= age

            val want = fit.lines(top.line, Sizes.BODY, w).coerceAtLeast(1)
            val rows = if (canAnswer(v)) rows(top.answer!!.options, w, fit) else emptyList()
            val asked = want * body
            val buttons = rows.size * (button + Sizes.GAP)
            if (rows.isNotEmpty() && asked + buttons <= left) {
                left -= asked + buttons
                var updated = keepAge
                val header = left >= head
                if (header) left -= head
                if (!updated && left >= age) { updated = true; left -= age }
                val open = shape == Shape.CARD && left >= button + Sizes.GAP
                return WidgetPlan(shape, want, true, rows, header, open, counts = updated, updated = updated, noteLines = noteLines)
            }
            // No answers here: read as much as fits, and open it.
            val open = left >= body + button + Sizes.GAP
            if (open) left -= button + Sizes.GAP
            val updated = keepAge || left >= 2 * body + age
            if (updated && !keepAge) left -= age
            val header = left >= body + head
            if (header) left -= head
            val lines = (left / body).toInt().coerceIn(1, want)
            return WidgetPlan(shape, lines, lines == want, emptyList(), header, open, counts = updated, updated = updated, noteLines = noteLines)
        }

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
    }
}
