package dev.zacx.muster.feature.widget

import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.model.ParsedSummary
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.model.PhoneSummaryParser
import java.time.Instant

/** What one widget draws: everything decided, nothing left for the drawing to work out. */
data class WidgetView(
    val state: State,
    /** The server it shows; null when there is none to show. */
    val tenant: String? = null,
    /** Its name, only when the phone has several servers. */
    val server: String? = null,
    val summary: PhoneSummary? = null,
    /** When muster last confirmed [summary] (this phone's clock, ms). */
    val readAt: Long = 0,
    /** This phone's clock minus muster's, ms. */
    val skew: Long = 0,
    val now: Long = 0,
    /** The last read failed; [summary] is from before that. */
    val unreachable: Boolean = false,
    /** Read long ago: dimmed. */
    val old: Boolean = false,
    /** A read somebody asked for is under way. */
    val refreshing: Boolean = false,
    /** muster advertises signed answers, and this phone has a key to sign with. */
    val canAnswer: Boolean = false,
    /** The same for a message to the chief, and there is a chief. */
    val canMessage: Boolean = false,
    val note: AnswerNote? = null,
) {
    enum class State {
        NO_SERVER,
        CHOOSE_SERVER,
        UNPAIRED,
        LOADING,

        /** Nothing held and the read failed. */
        UNREACHABLE,
        SERVER_TOO_OLD,
        APP_TOO_OLD,

        /** [summary] is there. */
        READY,
    }

    /** What it says about "does anything need me?". */
    sealed interface Headline {
        data class Count(val n: Int) : Headline

        /** 🔴 Not known. Never drawn as 0, never as "nothing". */
        data object Unknown : Headline

        /** muster said so, and just now. */
        data object Clear : Headline

        /** muster said so at [WidgetView.readAt]; it may no longer be true. */
        data object WasClear : Headline
    }

    /** What is shown is no longer certain: it is dimmed, says its age, and its timers stand still. */
    val uncertain: Boolean get() = old || unreachable

    val headline: Headline
        get() {
            val s = summary ?: return Headline.Unknown
            val n = s.counts.needsYou
            return when {
                n == null -> Headline.Unknown
                n > 0 -> Headline.Count(n)
                // A question is listed but the count says none: believe the question.
                s.decisions.isNotEmpty() -> Headline.Count(s.decisions.size)
                uncertain -> Headline.WasClear
                else -> Headline.Clear
            }
        }

    /** The question the widget puts first. */
    val top: PhoneSummary.Decision? get() = summary?.decisions?.firstOrNull()

    /** muster's [t] on this phone's clock, ms. */
    fun local(t: Instant): Long = t.toEpochMilli() + skew

    companion object {
        /** Two missed 15 minute reads and a bit. */
        const val OLD_AFTER_MS = 35 * 60_000L

        /** How long "Sending…" is believed when nothing more is heard (the app was killed mid-send). */
        const val SENDING_BOUND_MS = 90_000L

        /** How long a failed or finished answer is still mentioned. */
        const val NOTE_MS = 10 * 60_000L

        /**
         * What a widget bound to [tenant] draws from what is held. [snapshot]
         * counts only when it was read under the pairing the phone has NOW.
         */
        fun of(
            tenants: Tenants,
            tenant: String?,
            snapshot: WidgetSnapshot?,
            now: Long,
            refreshing: Boolean = false,
            sendUnknown: String = "",
        ): WidgetView {
            if (tenants.all.isEmpty()) return WidgetView(State.NO_SERVER, now = now)
            val t = tenants.byId(tenant) ?: return WidgetView(State.CHOOSE_SERVER, now = now)
            val base = WidgetView(
                State.LOADING, t.id, if (tenants.all.size > 1) t.label else null, now = now, refreshing = refreshing,
            )
            val rec = t.device
            if (!rec.paired) return base.copy(state = State.UNPAIRED)
            val s = snapshot?.takeIf { belongsTo(it, rec) } ?: return base
            return when (s.problem) {
                ReadProblem.SERVER_TOO_OLD -> base.copy(state = State.SERVER_TOO_OLD)
                ReadProblem.APP_TOO_OLD -> base.copy(state = State.APP_TOO_OLD)
                ReadProblem.NONE, ReadProblem.UNREACHABLE -> {
                    val failed = s.problem == ReadProblem.UNREACHABLE
                    val summary = (s.body?.let(PhoneSummaryParser::parse) as? ParsedSummary.Ok)?.summary
                        ?: return base.copy(state = if (failed) State.UNREACHABLE else State.LOADING)
                    val canSign = rec.keyAlias != null
                    base.copy(
                        state = State.READY,
                        summary = summary,
                        readAt = s.readAt,
                        skew = s.skew,
                        unreachable = failed,
                        // A clock set back makes the age negative: that is not fresh either.
                        old = now - s.readAt !in -60_000L..OLD_AFTER_MS,
                        canAnswer = canSign && rec.servesActions == true,
                        canMessage = canSign && rec.servesChiefMessage == true && summary.chief != null,
                        note = s.note?.let { note(it, now, sendUnknown) },
                    )
                }
            }
        }

        fun belongsTo(s: WidgetSnapshot, rec: DeviceRecord): Boolean = rec.paired && s.device == rec.deviceId

        private fun note(n: AnswerNote, now: Long, sendUnknown: String): AnswerNote? {
            val age = now - n.at
            return when {
                n.state == AnswerNote.State.SENDING && age !in -60_000L..SENDING_BOUND_MS ->
                    if (age in -60_000L..NOTE_MS) n.copy(state = AnswerNote.State.GONE, message = sendUnknown) else null
                age !in -60_000L..NOTE_MS -> null
                else -> n
            }
        }
    }
}
