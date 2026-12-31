package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.res.Configuration
import android.text.TextUtils
import android.text.format.DateFormat
import dev.zacx.muster.core.model.PhoneSummary
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/** The widget's sentences, from what [WidgetView] decided. */
internal class WidgetWords(phone: Context) {
    private val context = inTextLanguage(phone)
    private val locale: Locale = context.resources.configuration.locales[0]

    /** The phone's own choice of 14:32 or 2:32 PM, whatever language the words are in. */
    private val hours = DateFormat.is24HourFormat(phone)

    /** The launcher writes a running time with the PHONE's digits: only when those are the words' too. */
    val canRun: Boolean = String.format(phone.resources.configuration.locales[0], "%d", 1234567890L) == String.format(locale, "%d", 1234567890L)

    /**
     * Days and times are in the PHONE's language, "Do 18:12" on a German one,
     * unless that is written with other digits or in the other direction than
     * the words around it: then in the words' own.
     */
    private val times: Locale = phone.resources.configuration.locales[0].takeIf {
        canRun && TextUtils.getLayoutDirectionFromLocale(it) == TextUtils.getLayoutDirectionFromLocale(locale)
    } ?: locale

    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    fun text(id: Int, vararg a: Any): String = s(id, *a)

    private fun format(at: Long, skeleton: String) = SimpleDateFormat(DateFormat.getBestDateTimePattern(times, skeleton), times).format(Date(at))

    fun sameDay(a: Long, b: Long): Boolean {
        val zone = ZoneId.systemDefault()
        return Instant.ofEpochMilli(a).atZone(zone).toLocalDate() == Instant.ofEpochMilli(b).atZone(zone).toLocalDate()
    }

    /** "14:32", or with its day when that is not today: an old time must not read as today's. */
    fun clock(at: Long, now: Long): String {
        val time = format(at, if (hours) "Hm" else "hm")
        return if (sameDay(at, now)) time else format(at, "MMMd") + ", " + time
    }

    /**
     * When something was read: "Thu 14:32", or "Jan 4, 14:32" when that is not
     * today. 🔴 The day is there from the first: a widget whose app was stopped
     * is never drawn again, so nothing can add it later.
     */
    fun stamp(at: Long, now: Long): String =
        if (sameDay(at, now)) format(at, if (hours) "EEEHm" else "EEEhm") else clock(at, now)

    /** The least that still says which day. */
    private fun stampShort(at: Long, now: Long): String = if (sameDay(at, now)) stamp(at, now) else format(at, "MMMd")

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
        val at = stamp(v.readAt, v.now)
        val ways = when {
            // The time stays: the app may be stopped in the middle of a read.
            v.refreshing -> listOf(s(R.string.widget_updating_since, at), at)
            v.soon -> listOf(s(R.string.widget_soon_since, at), s(R.string.widget_soon_short, at), at)
            narrow -> listOf(s(R.string.widget_updated, at), at)
            v.unreachable -> listOf(s(R.string.widget_unreachable_since, at), s(R.string.widget_unreachable_since_short, at), at)
            else -> listOf(s(R.string.widget_updated, at), at)
        }
        // The first that can be read whole; of an old one, at the last, its day alone.
        return ways.firstOrNull(fits) ?: stampShort(v.readAt, v.now)
    }

    /** The same, said in full for a screen reader. */
    fun ageSpoken(v: WidgetView): String = age(v.copy(refreshing = false))

    /** The number alone, and when. For the last resort of the one-line size. */
    fun numberAndDay(v: WidgetView): String = s(R.string.widget_join, number(count(v)), stampShort(v.readAt, v.now))

    fun needWord(n: Int?): String = context.resources.getQuantityString(R.plurals.widget_need_you, n ?: 2)

    fun needSpoken(n: Int?): String =
        if (n == null) s(R.string.widget_need_you_unknown) else context.resources.getQuantityString(R.plurals.widget_need_you_spoken, n, n)

    fun number(n: Int?): String = n?.let { String.format(locale, "%d", it) } ?: s(R.string.widget_unknown_mark)

    fun headline(v: WidgetView, short: Boolean = false): String = when (val h = v.headline) {
        is WidgetView.Headline.Count -> needSpoken(h.n)
        WidgetView.Headline.Unknown -> if (short) number(null) + " " + needWord(null) else s(R.string.widget_unknown)
        WidgetView.Headline.Clear -> s(if (short) R.string.widget_clear_short else R.string.widget_clear)
        WidgetView.Headline.WasClear -> s(if (short) R.string.widget_was_clear_short else R.string.widget_was_clear, stamp(v.readAt, v.now))
    }

    /**
     * The headline on [lines] lines at most. 🔴 Never cut: "All clear at 8:32"
     * without its end says that all is clear now. What does not fit whole is
     * said by the number alone, or by the mark for "not known".
     */
    fun headlineShort(v: WidgetView, fits: (String) -> Boolean): String {
        val s = headline(v, short = true)
        if (fits(s)) return s
        return number(count(v))
    }

    /** How many need the person, as far as that is certain now: an old "nothing" is not a nothing now. */
    fun count(v: WidgetView): Int? = when (val h = v.headline) {
        is WidgetView.Headline.Count -> h.n
        WidgetView.Headline.Clear -> 0
        else -> null
    }

    fun more(n: Int): String = context.resources.getQuantityString(R.plurals.widget_more_need_you, n, n)

    /** "3 finished", and how many of them today when every one is listed with its time. */
    fun finishedTitle(v: WidgetView): String {
        val sum = v.summary ?: return ""
        val n = sum.counts.finished ?: return s(R.string.widget_finished)
        val listed = sum.agents.filter { it.state == PhoneSummary.AgentState.FINISHED }
        val today = listed.count { a -> a.since?.let { sameDay(v.local(it), v.now) } == true }
        return when {
            listed.size != n || today == 0 || listed.any { it.since == null } -> s(R.string.widget_count_named, n, s(R.string.widget_finished))
            today == n -> s(R.string.widget_finished_today, n)
            else -> s(R.string.widget_finished_some_today, n, today)
        }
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
            .joinToString(" · ") { (n, word) -> named(n, word) }
    }

    /** The same, one to a line, for a narrow widget. */
    fun countLines(v: WidgetView): List<String> {
        val sum = v.summary ?: return emptyList()
        return listOf(sum.counts.working to R.string.widget_working, sum.counts.finished to R.string.widget_finished)
            .filter { it.first != null || sum.partial }.map { (n, word) -> named(n, word) }
    }

    /** "5 working", or "– working". */
    fun named(n: Int?, word: Int): String = if (n == null) number(null) + " " + s(word) else s(R.string.widget_count_named, n, s(word))

    /**
     * "1 of 2 · 12 min": where the first question stands, and how long it has
     * waited. Its place only when the questions listed are all there are.
     */
    fun position(v: WidgetView): String {
        val d = v.top ?: return ""
        val of = v.summary?.decisions?.size ?: 0
        val place = if (of > 1 && v.unlisted == 0) s(R.string.widget_position, 1, of) else null
        return listOfNotNull(place, waited(v, d)).joinToString(" · ")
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

    companion object {
        /** [phone], with the words' own language for whatever is written among them. */
        private fun inTextLanguage(phone: Context): Context {
            val language = Locale.forLanguageTag(phone.getString(R.string.widget_text_language))
            val config = phone.resources.configuration
            if (config.locales[0].language == language.language) return phone
            return phone.createConfigurationContext(Configuration(config).apply { setLocale(language) })
        }
    }
}
