package dev.zacx.muster.feature.widget

import dev.zacx.muster.core.model.PhoneSummary

/** What the overview says: one short line for each of the other tabs. */
internal object Overview {
    class Line(
        val tab: WidgetTab,
        /** The number, or the newest page's title. */
        val lead: String,
        /** More of it, in a quieter voice; "" for none. */
        val detail: String,
        /** All of it, for a screen reader. */
        val spoken: String,
        /** It asks for something. */
        val alert: Boolean = false,
        /** [lead] is somebody's own words, and may end in "…". */
        val cuts: Boolean = false,
        /** [lead] has room where it is to be drawn. */
        val fits: Boolean = true,
    )

    /** What needs you, what works, what the chief has in flight, and the newest page. [fits]: a lead has room on one line. */
    fun of(v: WidgetView, words: WidgetWords, fits: (String) -> Boolean): List<Line> {
        val sum = v.summary ?: return emptyList()
        return listOf(asks(v, words, fits), sessions(v, sum, words, fits), chief(v, sum, words, fits), pages(v, sum, words, fits))
    }

    private fun line(tab: WidgetTab, ways: List<String>, detail: String, words: WidgetWords, fits: (String) -> Boolean, alert: Boolean = false): Line {
        val lead = ways.firstOrNull(fits)
        return Line(tab, lead ?: ways.last(), detail, listOf(words.tab(tab), ways.first(), detail).filter { it.isNotEmpty() }.joinToString(", "), alert, fits = lead != null)
    }

    private fun asks(v: WidgetView, words: WidgetWords, fits: (String) -> Boolean): Line {
        val h = v.headline
        val counts = h is WidgetView.Headline.Count
        // 🔴 The last way is the mark for "not known", or the number: never a sentence cut so that it says something else.
        val ways = listOf(words.headline(v), words.headline(v, short = true), words.number(words.count(v)))
        return line(WidgetTab.ASKS, ways, if (counts) v.top?.let { it.line.ifEmpty { it.who } }.orEmpty() else "", words, fits, alert = counts && !v.uncertain)
    }

    private fun sessions(v: WidgetView, sum: PhoneSummary, words: WidgetWords, fits: (String) -> Boolean): Line {
        val n = sum.counts.working ?: return unknown(WidgetTab.SESSIONS, words, fits)
        val names = sum.agents.filter { it.state == PhoneSummary.AgentState.WORKING }.joinToString(", ") { it.name }
        val quiet = sum.counts.quiet?.takeIf { it > 0 }?.let { words.named(it, R.string.widget_quiet) }.orEmpty()
        // The tab counts both, so the quiet ones are said here too, or the two numbers seem to disagree.
        val detail = listOf(quiet, names).filter { it.isNotEmpty() }.joinToString(" · ")
        return line(WidgetTab.SESSIONS, listOf(words.named(n.takeIf { it > 0 || !v.uncertain }, R.string.widget_working)), detail, words, fits)
    }

    private fun chief(v: WidgetView, sum: PhoneSummary, words: WidgetWords, fits: (String) -> Boolean): Line {
        val a = sum.chiefWork as? PhoneSummary.Area.Known ?: return missing(WidgetTab.CHIEF, sum.chiefWork, words, fits)
        // First of all what is stuck: a line that only counts looks calm.
        val stuck = a.items.count { it.state == PhoneSummary.WorkState.WAITING }.takeIf { it > 0 }?.let(words::needLook)
        val news = sum.chief?.unread?.takeIf { it > 0 }?.let(words::messages)
        val detail = listOfNotNull(stuck, news).joinToString(" · ").ifEmpty { a.items.firstOrNull()?.title.orEmpty() }
        val n = a.total?.takeIf { it > 0 || !v.uncertain }
        val count = words.named(n, R.string.widget_in_flight)
        return line(WidgetTab.CHIEF, listOf(words.text(R.string.widget_chief_has, count), count), detail, words, fits)
    }

    private fun pages(v: WidgetView, sum: PhoneSummary, words: WidgetWords, fits: (String) -> Boolean): Line {
        val a = sum.pages as? PhoneSummary.Area.Known ?: return missing(WidgetTab.PAGES, sum.pages, words, fits)
        val p = a.items.firstOrNull() ?: return line(WidgetTab.PAGES, listOf(words.empty(v, WidgetTab.PAGES), words.tab(WidgetTab.PAGES)), "", words, fits)
        val at = p.updatedAt?.let { words.text(R.string.widget_latest_page, words.ago((v.now - v.local(it)).coerceAtLeast(0))) } ?: words.text(R.string.widget_latest_page_alone)
        return Line(WidgetTab.PAGES, p.title, at, listOf(words.tab(WidgetTab.PAGES), p.title, at).filter { it.isNotEmpty() }.joinToString(", "), cuts = true)
    }

    private fun missing(tab: WidgetTab, a: PhoneSummary.Area<*>, words: WidgetWords, fits: (String) -> Boolean): Line =
        when (a) {
            PhoneSummary.Area.NotServed -> line(tab, listOf(words.tab(tab)), words.text(R.string.widget_area_old_short), words, fits)
            PhoneSummary.Area.NotAsked -> line(tab, listOf(words.tab(tab)), words.text(R.string.widget_area_not_asked_short), words, fits)
            else -> unknown(tab, words, fits)
        }

    private fun unknown(tab: WidgetTab, words: WidgetWords, fits: (String) -> Boolean) =
        line(tab, listOf(words.tab(tab)), words.text(R.string.widget_area_unknown_short), words, fits)
}
