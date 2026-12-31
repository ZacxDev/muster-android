package dev.zacx.muster.feature.widget

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import dev.zacx.muster.core.model.PhoneSummary
import java.time.Instant
import java.time.ZoneId
import java.util.Date

/** The widget's sentences, from what [WidgetView] decided. */
internal class WidgetWords(private val context: Context) {
    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    /** "14:32", or with its day when that is not today: an old time must not read as today's. */
    fun clock(at: Long, now: Long): String {
        val zone = ZoneId.systemDefault()
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val time = DateFormat.getTimeFormat(context).format(Date(at))
        if (day(at) == day(now)) return time
        return DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR) + ", " + time
    }

    fun ago(ms: Long): String {
        val min = ms / 60_000
        return when {
            min < 1 -> s(R.string.widget_now)
            min < 60 -> s(R.string.widget_minutes, min.toInt())
            min < 48 * 60 -> s(R.string.widget_hours, (min / 60).toInt())
            else -> s(R.string.widget_days, (min / (24 * 60)).toInt())
        }
    }

    /** How old what is shown is. [narrow]: two cells wide, where the time itself must not be cut off. */
    fun age(v: WidgetView, narrow: Boolean = false, fits: (String) -> Boolean = { true }): String {
        if (v.refreshing) return s(R.string.widget_updating)
        val at = clock(v.readAt, v.now)
        val ways = when {
            narrow -> listOf(s(R.string.widget_updated, at), at)
            v.unreachable -> listOf(s(R.string.widget_unreachable_since, at), s(R.string.widget_unreachable_since_short, at), at)
            else -> listOf(s(R.string.widget_updated, at), at)
        }
        // The first that can be read whole; at the last, its day (or its hour) alone.
        return ways.firstOrNull(fits) ?: at.substringBefore(", ")
    }

    /** The same, said in full for a screen reader. */
    fun ageSpoken(v: WidgetView): String = age(v.copy(refreshing = false))

    fun needWord(n: Int?): String = context.resources.getQuantityString(R.plurals.widget_need_you, n ?: 2)

    fun needSpoken(n: Int?): String =
        if (n == null) s(R.string.widget_need_you_unknown) else context.resources.getQuantityString(R.plurals.widget_need_you_spoken, n, n)

    fun number(n: Int?): String = n?.toString() ?: s(R.string.widget_unknown_mark)

    fun headline(v: WidgetView, short: Boolean = false): String = when (val h = v.headline) {
        is WidgetView.Headline.Count -> needSpoken(h.n)
        WidgetView.Headline.Unknown -> if (short) number(null) + " " + needWord(null) else s(R.string.widget_unknown)
        WidgetView.Headline.Clear -> s(if (short) R.string.widget_clear_short else R.string.widget_clear)
        WidgetView.Headline.WasClear -> s(if (short) R.string.widget_was_clear_short else R.string.widget_was_clear, clock(v.readAt, v.now))
    }

    /**
     * The headline on [lines] lines at most. 🔴 Never cut: "All clear at 8:32"
     * without its end says that all is clear now. What does not fit whole is
     * said by the number alone, or by the mark for "not known".
     */
    fun headlineShort(v: WidgetView, fits: (String) -> Boolean): String {
        val s = headline(v, short = true)
        if (fits(s)) return s
        return number((v.headline as? WidgetView.Headline.Count)?.n)
    }

    fun countNamed(n: Int?, word: Int): String = if (n == null) s(R.string.widget_count_unknown, s(word)) else s(R.string.widget_count_named, n, s(word))

    /**
     * "5 working · 3 finished · 1 quiet". A count that is not known is left
     * out when its feature is off, and marked when it could not be read.
     */
    fun counts(v: WidgetView, quiet: Boolean = false): String {
        val sum = v.summary ?: return ""
        val c = sum.counts
        return listOfNotNull(
            c.working to R.string.widget_working,
            c.finished to R.string.widget_finished,
            (c.quiet to R.string.widget_quiet).takeIf { quiet && (c.quiet ?: 0) > 0 },
        ).filter { it.first != null || sum.partial }
            .joinToString(" · ") { (n, word) -> number(n) + " " + s(word) }
    }

    /** "1 of 2 · 12 min": where the first question stands, and how long it has waited. */
    fun position(v: WidgetView): String {
        val d = v.top ?: return ""
        val of = maxOf(v.summary?.counts?.needsYou ?: 0, v.summary?.decisions?.size ?: 0)
        val waited = waited(v, d)
        val place = if (of > 1) s(R.string.widget_position, 1, of) else null
        return listOfNotNull(place, waited).joinToString(" · ")
    }

    fun waited(v: WidgetView, d: PhoneSummary.Decision): String? = d.since?.let { ago((v.now - v.local(it)).coerceAtLeast(0)) }

    fun agentState(state: PhoneSummary.AgentState): String = s(
        when (state) {
            PhoneSummary.AgentState.WORKING -> R.string.widget_working
            PhoneSummary.AgentState.QUIET -> R.string.widget_quiet
            PhoneSummary.AgentState.FINISHED -> R.string.widget_finished
        },
    )

    /** [message] in two or three words, for the sizes where the sentence does not fit. */
    fun messageShort(state: WidgetView.State): String = s(
        when (state) {
            WidgetView.State.NO_SERVER -> R.string.widget_no_server_short
            WidgetView.State.CHOOSE_SERVER -> R.string.widget_choose_server_short
            WidgetView.State.UNPAIRED -> R.string.widget_unpaired_short
            WidgetView.State.LOADING, WidgetView.State.READY -> R.string.widget_loading
            WidgetView.State.UNREACHABLE -> R.string.widget_unreachable_short
            WidgetView.State.SERVER_TOO_OLD -> R.string.widget_server_too_old_short
            WidgetView.State.APP_TOO_OLD -> R.string.widget_app_too_old_short
        },
    )

    /** Why there is nothing to draw, and what a tap does. */
    fun message(state: WidgetView.State): String = s(
        when (state) {
            WidgetView.State.NO_SERVER -> R.string.widget_no_server
            WidgetView.State.CHOOSE_SERVER -> R.string.widget_choose_server
            WidgetView.State.UNPAIRED -> R.string.widget_unpaired
            WidgetView.State.LOADING, WidgetView.State.READY -> R.string.widget_loading
            WidgetView.State.UNREACHABLE -> R.string.widget_unreachable
            WidgetView.State.SERVER_TOO_OLD -> R.string.widget_server_too_old
            WidgetView.State.APP_TOO_OLD -> R.string.widget_app_too_old
        },
    )

    /** What became of the last answer, for the question it was about; null: nothing to say. */
    fun note(n: AnswerNote): String? = when (n.state) {
        AnswerNote.State.SENDING -> s(R.string.widget_sending)
        AnswerNote.State.SENT -> s(R.string.widget_sent)
        AnswerNote.State.GONE, AnswerNote.State.FAILED -> n.message
    }
}
