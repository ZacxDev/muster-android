package dev.zacx.muster.feature.widget

import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.model.ParsedSummary
import dev.zacx.muster.core.model.PhoneSummary
import dev.zacx.muster.core.model.PhoneSummaryParser
import androidx.compose.ui.unit.DpSize
import java.time.Instant

/** What one widget draws: everything decided, nothing left for the drawing to work out. */
data class WidgetView(
    val state: State,
    /** The server it shows; null when there is none to show. */
    val tenant: String? = null,
    /** Its name, only when the phone has several servers: then every size and the confirmation say it. */
    val server: String? = null,
    /** The part of [server] that tells it from the phone's others, for the narrow sizes. */
    val serverShort: String? = null,
    val summary: PhoneSummary? = null,
    /** When muster last confirmed [summary] (this phone's clock, ms). */
    val readAt: Long = 0,
    /** This phone's clock minus muster's, ms. */
    val skew: Long = 0,
    /** This phone's clock, or later than it when the clock was set back since the read. */
    val now: Long = 0,
    /** The last read failed; [summary] is from before that. */
    val unreachable: Boolean = false,
    /** Read long ago: dimmed. */
    val old: Boolean = false,
    /** A read somebody asked for is under way. */
    val refreshing: Boolean = false,
    /** A read somebody asked for has to wait a little: muster wants a pause. */
    val soon: Boolean = false,
    /** muster advertises signed answers, and this phone has a key to sign with. */
    val canAnswer: Boolean = false,
    /** The same for a message to the chief, and there is a chief. */
    val canMessage: Boolean = false,
    val note: AnswerNote? = null,
    /** The sizes the launcher gives this widget, dp; empty: not known, and the layouts keep to their smallest. */
    val sizes: List<DpSize> = emptyList(),
    /** Which tab THIS widget is on, where it has tabs. */
    val tab: WidgetTab = WidgetTab.OVERVIEW,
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

    /** How many wait that are not among the listed questions (a stalled agent, or past the ten the server lists). */
    val unlisted: Int get() = ((summary?.counts?.needsYou ?: 0) - (summary?.decisions?.size ?: 0)).coerceAtLeast(0)

    /** The question the widget puts first. */
    val top: PhoneSummary.Decision? get() = summary?.decisions?.firstOrNull()

    /** How many things [t]'s tab holds, as far as the server said; null: not known, or nothing to count. */
    fun count(t: WidgetTab): Int? = when (t) {
        WidgetTab.OVERVIEW -> null
        WidgetTab.CHIEF -> total(summary?.chiefWork)
        WidgetTab.SESSIONS -> summary?.counts?.let { c -> c.working?.plus(c.quiet ?: 0) }
        WidgetTab.ASKS -> when (val h = headline) {
            is Headline.Count -> h.n
            Headline.Clear -> 0
            else -> null
        }
        WidgetTab.PAGES -> total(summary?.pages)
    }

    private fun total(a: PhoneSummary.Area<*>?): Int? = (a as? PhoneSummary.Area.Known<*>)?.total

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
            /** The clock nobody can set, and which start of the phone it counts from ([WidgetSnapshot.readTick]). */
            tick: Long = 0,
            boot: Int = 0,
        ): WidgetView {
            if (tenants.all.isEmpty()) return WidgetView(State.NO_SERVER, now = now)
            val t = tenants.byId(tenant) ?: return WidgetView(State.CHOOSE_SERVER, now = now)
            val base = WidgetView(
                State.LOADING, t.id, if (tenants.all.size > 1) t.label else null,
                if (tenants.all.size > 1) shortLabel(t.label, tenants.all.map { it.label }) else null, now = now, refreshing = refreshing,
            )
            val rec = t.device
            if (!rec.paired) return base.copy(state = State.UNPAIRED)
            val s = snapshot?.takeIf { belongsTo(it, rec) } ?: return base
            return when (s.problem) {
                ReadProblem.SERVER_TOO_OLD -> base.copy(state = State.SERVER_TOO_OLD)
                ReadProblem.APP_TOO_OLD -> base.copy(state = State.APP_TOO_OLD)
                ReadProblem.NONE, ReadProblem.UNREACHABLE -> {
                    val failed = s.problem == ReadProblem.UNREACHABLE
                    val summary = (s.body?.let { PhoneSummaryParser.parse(it, s.asked) } as? ParsedSummary.Ok)?.summary
                        ?: return base.copy(state = if (failed) State.UNREACHABLE else State.LOADING)
                    val canSign = rec.keyAlias != null
                    val age = age(s, now, tick, boot)
                    base.copy(
                        state = State.READY,
                        summary = summary,
                        readAt = s.readAt,
                        skew = s.skew,
                        unreachable = failed,
                        // A clock set back makes the age negative: that is not fresh either.
                        old = age !in -60_000L..OLD_AFTER_MS,
                        now = maxOf(now, s.readAt + age),
                        canAnswer = canSign && rec.servesActions == true,
                        canMessage = canSign && rec.servesChiefMessage == true && summary.chief != null,
                        note = s.note?.let { note(it, now, sendUnknown) },
                    )
                }
            }
        }

        /**
         * How long ago [s] was read, ms: by the phone's clock, or by the time
         * since it started when that is more (the clock was set back). After a
         * restart only the clock is left, and a negative age then means that
         * it cannot be known.
         */
        fun age(s: WidgetSnapshot, now: Long, tick: Long, boot: Int): Long {
            val wall = now - s.readAt
            return if (boot != 0 && s.boot == boot && tick >= s.readTick) maxOf(wall, tick - s.readTick) else wall
        }

        /** [label] without the parts at its ends that every one of [all] has: "a" of a.example.test and b.example.test. */
        fun shortLabel(label: String, all: List<String>): String {
            val split = all.map { it.split('.') }
            val shortest = split.minOf { it.size }
            var head = 0
            while (head < shortest && split.all { it[head] == split[0][head] }) head++
            var tail = 0
            while (tail < shortest - head && split.all { it[it.size - 1 - tail] == split[0][split[0].size - 1 - tail] }) tail++
            val own = label.split('.')
            return own.subList(head, own.size - tail).joinToString(".").ifEmpty { label }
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
