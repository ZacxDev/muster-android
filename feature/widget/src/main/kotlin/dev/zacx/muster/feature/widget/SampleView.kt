package dev.zacx.muster.feature.widget

import android.content.Context
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.model.PhoneSummary.AgentState
import java.time.Instant

/** The picker's example: made-up names, never anything of the person's own. */
internal object SampleView {
    fun of(context: Context, now: Long): WidgetView {
        fun ago(min: Long) = Instant.ofEpochMilli(now - min * 60_000)
        fun s(id: Int) = context.getString(id)
        fun agent(name: Int, state: AgentState, min: Long) = PhoneSummary.Agent("", s(name), state, ago(min), null)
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
                    agent(R.string.widget_sample_agent_4, AgentState.FINISHED, 40),
                ),
                chief = PhoneSummary.Chief(1, null),
            ),
            readAt = now, now = now, canAnswer = true, canMessage = true,
        )
    }
}
