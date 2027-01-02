package dev.zacx.muster.feature.widget

import android.content.Context
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.model.PhoneSummary.AgentState
import dev.zacx.muster.core.model.PhoneSummary.WorkState
import java.time.Instant

/** The picker's example: made-up names, never anything of the person's own. */
internal object SampleView {
    fun of(context: Context, now: Long): WidgetView {
        fun ago(min: Long) = Instant.ofEpochMilli(now - min * 60_000)
        fun s(id: Int) = context.getString(id)
        fun agent(name: Int, state: AgentState, min: Long) = PhoneSummary.Agent("", s(name), state, ago(min), null)
        fun work(title: Int, state: WorkState, min: Long) = PhoneSummary.WorkItem("", s(title), state, "", ago(min), null)
        return WidgetView(
            state = WidgetView.State.READY,
            tenant = "sample",
            summary = PhoneSummary(
                asOf = ago(0), numbersOnly = false, partial = false,
                counts = PhoneSummary.Counts(needsYou = 2, working = 5, finished = 3, quiet = 1),
                decisions = listOf(
                    PhoneSummary.Decision(
                        "1", s(R.string.widget_sample_who), s(R.string.widget_sample_line), ago(12), null,
                        PhoneSummary.Answer(1, listOf(s(R.string.widget_sample_option_a), s(R.string.widget_sample_option_b))),
                    ),
                    PhoneSummary.Decision("2", s(R.string.widget_sample_who_2), s(R.string.widget_sample_line_2), ago(31), null, null),
                ),
                agents = listOf(
                    agent(R.string.widget_sample_agent_1, AgentState.WORKING, 64),
                    agent(R.string.widget_sample_agent_2, AgentState.WORKING, 18),
                    agent(R.string.widget_sample_agent_3, AgentState.QUIET, 125),
                ),
                chief = PhoneSummary.Chief(0, null),
                chiefWork = PhoneSummary.Area.Known(
                    7, listOf(work(R.string.widget_sample_work_1, WorkState.WORKING, 22), work(R.string.widget_sample_work_2, WorkState.QUEUED, 50)),
                ),
                pages = PhoneSummary.Area.Known(12, listOf(PhoneSummary.Page("", s(R.string.widget_sample_page_1), ago(5), null))),
            ),
            readAt = now, now = now, canAnswer = true, canMessage = true,
        )
    }
}
