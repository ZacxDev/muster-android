package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.res.Configuration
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

    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    fun text(id: Int, vararg a: Any): String = s(id, *a)

    /** 🔴 Days and times in the language of the words around them, never the phone's: "Updated vie, 8:18 p. m." is neither. */
    private fun format(at: Long, skeleton: String) = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(at))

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

    fun tab(t: WidgetTab): String = s(
        when (t) {
            WidgetTab.OVERVIEW -> R.string.widget_tab_overview
            WidgetTab.CHIEF -> R.string.widget_tab_chief
            WidgetTab.SESSIONS -> R.string.widget_tab_sessions
            WidgetTab.ASKS -> R.string.widget_tab_asks
            WidgetTab.PAGES -> R.string.widget_tab_pages
        },
    )

    /** What a tab's count counts: "5 working · 1 quiet". null: not known, or an old "none", which is not a none now. */
    private fun counted(v: WidgetView, t: WidgetTab): String? {
        val n = v.count(t) ?: return null
        if (n == 0 && v.uncertain) return null
        return when (t) {
            WidgetTab.OVERVIEW -> null
            WidgetTab.CHIEF -> named(n, R.string.widget_in_flight)
            WidgetTab.SESSIONS -> {
                val quiet = v.summary?.counts?.quiet ?: 0
                listOfNotNull(named(n - quiet, R.string.widget_working), if (quiet > 0) named(quiet, R.string.widget_quiet) else null).joinToString(" · ")
            }
            WidgetTab.ASKS -> headline(v)
            WidgetTab.PAGES -> context.resources.getQuantityString(R.plurals.widget_pages_count, n, n)
        }
    }

    fun tabSpoken(v: WidgetView, t: WidgetTab): String {
        val says = counted(v, t)?.let { s(R.string.widget_tab_spoken_count, tab(t), it) } ?: s(R.string.widget_tab_spoken, tab(t))
        return if (v.tab == t) s(R.string.widget_tab_spoken_here, says) else says
    }

    /** A count on a tab, with muster's own stop at 99 (internal/ui/nav_tabs.go, navTabCount). */
    fun badge(n: Int): String = if (n > 99) s(R.string.widget_tab_many) else number(n)

    /** What stands over a tab's rows: the first way to say it that [fits], at the last its name. Never a sentence cut short. */
    fun title(v: WidgetView, t: WidgetTab, fits: (String) -> Boolean): String {
        val ways = when (t) {
            WidgetTab.OVERVIEW -> listOfNotNull(v.server, v.serverShort).ifEmpty { listOf(s(R.string.widget_name)) }
            WidgetTab.ASKS -> if (v.headline == WidgetView.Headline.Unknown) emptyList() else listOf(headline(v), headline(v, short = true))
            WidgetTab.SESSIONS -> counted(v, t)?.let { all -> listOf(all, all.substringBefore(" · ")) }.orEmpty()
            else -> listOfNotNull(counted(v, t))
        }.let { if (t != WidgetTab.ASKS && v.count(t) == 0 && !v.uncertain) listOf(empty(v, t)) else it }
        return ways.firstOrNull(fits) ?: if (t == WidgetTab.OVERVIEW) ways.last() else tab(t)
    }

    /** What a tab with no rows says. 🔴 "Nothing" only as the server's own word at a read that was good and recent. */
    fun empty(v: WidgetView, t: WidgetTab): String {
        val sum = v.summary ?: return ""
        val area = when (t) {
            WidgetTab.CHIEF -> sum.chiefWork
            WidgetTab.PAGES -> sum.pages
            else -> null
        }
        val n = v.count(t)
        return when {
            area == PhoneSummary.Area.NotServed -> s(R.string.widget_area_old)
            area == PhoneSummary.Area.NotAsked -> s(R.string.widget_area_not_asked)
            t == WidgetTab.ASKS -> headline(v)
            n == null && t == WidgetTab.CHIEF && sum.chief == null && !sum.partial -> s(R.string.widget_no_chief)
            n == null -> s(if (sum.partial) R.string.widget_area_failed else R.string.widget_area_unknown)
            n > 0 -> counted(v, t).orEmpty()
            v.uncertain -> s(R.string.widget_was_none, stamp(v.readAt, v.now))
            t == WidgetTab.CHIEF -> s(R.string.widget_no_work)
            t == WidgetTab.PAGES -> s(R.string.widget_no_pages)
            else -> s(R.string.widget_no_agents)
        }
    }

    fun needLook(n: Int): String = context.resources.getQuantityString(R.plurals.widget_need_look, n, n)

    fun messages(n: Int): String = context.resources.getQuantityString(R.plurals.widget_chief_messages, n, n)

    /** muster's words on a row of its Pages (internal/ui/page_rows.go). */
    fun updated(ms: Long): String = if (ms < 60_000) s(R.string.widget_updated_now) else s(R.string.widget_updated_ago, ago(ms))

    /** null: a state this app does not know, of which it says nothing. */
    fun workState(state: PhoneSummary.WorkState): String? = when (state) {
        PhoneSummary.WorkState.WORKING -> s(R.string.widget_working)
        PhoneSummary.WorkState.WAITING -> s(R.string.widget_waiting_state)
        PhoneSummary.WorkState.QUEUED -> s(R.string.widget_queued)
        PhoneSummary.WorkState.FINISHED -> s(R.string.widget_finished)
        PhoneSummary.WorkState.OTHER -> null
    }

    /** [s] at the beginning of a line. */
    fun capital(s: String): String = s.replaceFirstChar { it.titlecase(locale) }

    fun countNamed(n: Int?, word: Int): String = if (n == null) s(R.string.widget_count_unknown, s(word)) else s(R.string.widget_count_named, n, s(word))

    /**
     * "5 working" and "3 finished", one to a line, for a narrow widget. A count
     * that is not known is left out when its feature is off, and marked when it
     * could not be read.
     */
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
