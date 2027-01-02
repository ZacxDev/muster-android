package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.TenantRepository
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.model.ParsedSummary
import dev.zacx.muster.core.model.PhoneSummaryParser
import dev.zacx.muster.core.net.DeviceApi
import dev.zacx.muster.feature.stepup.StepUpStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** The application, as the widget's classes that Android starts by themselves find it. */
interface WidgetHost {
    val widgets: WidgetCenter
}

/**
 * Everything the home screen widget does besides drawing: reads the summary,
 * keeps it, and says what each widget shows.
 *
 * - **It reads only for a placed widget.** With none on a home screen nothing
 *   is asked of any server, whatever woke the app.
 * - **At most one read per server at a time** ([refresh]). A signal that comes
 *   while one is in flight causes ONE more after it, however many come: a read
 *   that began before a change cannot be trusted to show it.
 * - **A summary lives no longer than its pairing** ([forget], and
 *   [WidgetView.belongsTo] on every draw).
 * - **It changes nothing on a server.** The only things it sends are the read,
 *   and (through [syncCapabilities]) whether this phone wants the silent signal.
 */
class WidgetCenter(
    private val context: Context,
    private val tenants: TenantRepository,
    private val store: SnapshotStore,
    val bindings: WidgetBindings,
    private val api: (origin: String) -> DeviceApi,
    /** Reads tenant's `/api/device/config` and records what it serves; false when it could not be read. */
    private val readConfig: suspend (tenant: String) -> Boolean,
    /** muster ended tenant's pairing: the app forgets it, by its one path for that. */
    private val onRevoked: suspend (tenant: String) -> Unit,
    /** Tells tenant's server again what this phone can show, if that changed. */
    private val advertise: suspend (tenant: String) -> Unit,
    /** Opens the app on tenant at a path (null: its home page). */
    private val open: (tenant: String?, path: String?) -> Intent,
    private val scope: CoroutineScope,
    private val redraw: suspend (appWidgetIds: List<Int>) -> Unit = { ids -> MusterWidget.redraw(context, ids) },
    private val work: WidgetWork = WidgetWork(context),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ticks: () -> Long = SystemClock::elapsedRealtime,
    private val pauseFor: suspend (Long) -> Unit = { delay(it) },
    private val boot: () -> Int = { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) },
) {
    /** One server's reads. Times are [ticks]. */
    private class Lane {
        val mutex = Mutex()

        @Volatile var startedAt = Long.MIN_VALUE

        /** muster said "not before" (429). */
        @Volatile var notBefore = Long.MIN_VALUE

        /** The reads of the last minute, oldest first; under [mutex]. */
        val recent = ArrayDeque<Long>()

        /** When the last push came, and when a job was asked for that has not begun yet; under this lane's monitor. */
        var signalledAt = Long.MIN_VALUE
        var jobAskedAt = Long.MIN_VALUE
    }

    private val lanes = ConcurrentHashMap<String, Lane>()
    private val changes = MutableStateFlow(0L)
    private val asked = MutableStateFlow<Set<String>>(emptySet())

    /** Somebody asked for a read that has to wait ([Outcome.LATER]) and has not come yet. */
    private val soon = MutableStateFlow<Set<String>>(emptySet())

    enum class Outcome { NOT_PLACED, UNPAIRED, COVERED, FRESH, UNCHANGED, REVOKED, TOO_OLD, FAILED,

        /** Not now: muster asked for a pause, or a minute's share of reads is used up. A job reads when it is over. */
        LATER,
    }

    // --- what a widget shows ----------------------------------------------------

    suspend fun view(appWidgetId: Int): WidgetView {
        val all = tenants.read()
        val t = bindings.tenantOf(appWidgetId, all)
        return WidgetView.of(
            all, t, t?.let { withNote(it, store.read(it)) }, clock(), refreshing = t != null && t in asked.value,
            sendUnknown = context.getString(R.string.widget_send_unknown), tick = ticks(), boot = boot(),
        ).copy(sizes = bindings.sizes(appWidgetId), tab = bindings.tab(appWidgetId), soon = t != null && t in soon.value)
    }

    /** [s] with what is known in this process of the last answer, which may not have reached the disk. */
    private fun withNote(tenant: String, s: WidgetSnapshot?): WidgetSnapshot? = s?.copy(note = notes.over(tenant, s.note))

    /**
     * [view], again whenever something it is made of changed, but never while
     * the one before is still being drawn. 🔴 Glance numbers its layouts and
     * keeps the number only after the drawing went out; a change that comes in
     * between makes it forget, the next drawing gets the same number, and the
     * launcher writes its words into the places of the one before (a count
     * stood where the time belongs, and the time was gone). Changes that come
     * meanwhile are drawn together, once.
     */
    fun views(appWidgetId: Int): Flow<WidgetView> = flow {
        changes.collect {
            emit(view(appWidgetId))
            pauseFor(DRAWING_MS)
            // The drawing is built on the thread that this runs on, so the first pause ends no sooner than that is done.
            // The second one is for what comes after: the number is kept.
            pauseFor(KEEPING_MS)
        }
    }.distinctUntilChanged()

    suspend fun tenantsNow(): Tenants = tenants.read()

    fun openIntent(tenant: String?, path: String?): Intent = open(tenant, path)

    /** Draws the widgets of [tenant] again (all of them: null). */
    suspend fun redrawWidgets(tenant: String? = null) {
        changes.update { it + 1 }
        val ids = if (tenant == null) bindings.placed() else bindings.widgetsOf(tenant, tenants.read())
        if (ids.isNotEmpty()) redraw(ids)
    }

    /**
     * A tab of widget [appWidgetId] was tapped. 🔴 It may come from a locked
     * phone: it changes which tab THIS widget draws, from what is held, and
     * nothing else. It asks no server anything.
     */
    suspend fun showTab(appWidgetId: Int, tab: WidgetTab) {
        if (appWidgetId !in bindings.placed()) return
        bindings.showTab(appWidgetId, tab)
        changes.update { it + 1 }
        redraw(listOf(appWidgetId))
    }

    /**
     * The launcher gave widget [appWidgetId] another size. 🔴 Up to Android 12
     * Glance draws it again by itself and hands the new size to that drawing
     * ([MusterWidget.provideGlance]), so nothing is done here: a second drawing
     * in the middle of that one mixes the two ([views]). Later versions of
     * Android leave it to the app.
     */
    suspend fun onResized(appWidgetId: Int) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S) return
        changes.update { it + 1 }
        redraw(listOf(appWidgetId))
    }

    // --- reading ----------------------------------------------------------------

    /**
     * Reads [tenant]'s summary, if a placed widget shows it. [askedAt]
     * ([ticks]) is when the reason for the read came up: a read that STARTED
     * after it already covers it.
     */
    suspend fun refresh(tenant: String, askedAt: Long = ticks()): Outcome {
        if (tenant !in bindings.tenantsShown(tenants.read())) return Outcome.NOT_PLACED
        val lane = lanes.getOrPut(tenant) { Lane() }
        return lane.mutex.withLock {
            // A request kept across a restart of the phone may name a later tick than now.
            if (lane.startedAt > minOf(askedAt, ticks())) return@withLock Outcome.COVERED
            val now = ticks()
            val wait = pause(lane, now)
            if (wait > 0) {
                Log.i(TAG, "summary read: in ${wait / 1000} s")
                work.readLater(tenant, wait)
                return@withLock Outcome.LATER
            }
            lane.startedAt = now
            lane.recent.addLast(now)
            val out = read(tenant)
            if (out != Outcome.LATER) soon.update { it - tenant }
            if (out == Outcome.LATER) work.readLater(tenant, pause(lane, ticks()))
            Log.i(TAG, "summary read: $out")
            redrawWidgets(tenant)
            if (out == Outcome.FRESH || out == Outcome.UNCHANGED) work.redrawWhenOld(WidgetView.OLD_AFTER_MS)
            out
        }
    }

    /**
     * How long no read may start, ms. 🔴 muster allows this phone 60 requests a
     * minute for EVERYTHING, the two of a signed answer among them. The reads
     * take [READS_A_MINUTE] of those at most, whatever asks for them, so an
     * answer always finds room.
     */
    private fun pause(lane: Lane, now: Long): Long {
        while (lane.recent.isNotEmpty() && now - lane.recent.first() >= MINUTE_MS) lane.recent.removeFirst()
        val share = if (lane.recent.size < READS_A_MINUTE) 0 else lane.recent.first() + MINUTE_MS - now
        val asked = if (lane.notBefore == Long.MIN_VALUE) 0 else lane.notBefore - now
        return maxOf(share, asked, 0)
    }

    private suspend fun read(tenant: String): Outcome {
        var rec = tenants.read().byId(tenant)?.device
        if (rec == null || !rec.paired) return unpaired(tenant)
        if (rec.servesState != true) {
            // Not advertised when last asked (or never asked): ask again before giving up, so an updated server is noticed.
            val read = readConfig(tenant)
            rec = tenants.read().byId(tenant)?.device
            if (rec == null || !rec.paired) return unpaired(tenant)
            if (rec.servesState != true) {
                return if (read) {
                    keep(tenant, rec) { WidgetSnapshot(problem = ReadProblem.SERVER_TOO_OLD) }
                    Outcome.TOO_OLD
                } else {
                    failed(tenant, rec)
                }
            }
        }
        val origin = rec.origin ?: return unpaired(tenant)
        val token = rec.token ?: return unpaired(tenant)
        val etag = store.read(tenant)?.takeIf { WidgetView.belongsTo(it, rec) && it.body != null }?.etag
        return when (val r = withContext(io) { runCatching { api(origin).state(token, etag) }.getOrNull() }) {
            is DeviceApi.StateResult.Fresh -> when (val p = PhoneSummaryParser.parse(r.body)) {
                is ParsedSummary.Ok -> {
                    val now = clock()
                    keep(tenant, rec) { old ->
                        WidgetSnapshot(
                            body = r.body, etag = r.etag, asked = PhoneSummaryParser.INCLUDE, readAt = now, readTick = ticks(), boot = boot(),
                            skew = p.summary.asOf?.let { now - it.toEpochMilli() } ?: 0,
                            // The outcome of an answer stands until its question is gone from the summary.
                            note = notes.settle(tenant, old?.note) { n ->
                                n.state == AnswerNote.State.SENDING || p.summary.decisions.any { it.answer?.ask == n.ask }
                            },
                        )
                    }
                    Outcome.FRESH
                }
                ParsedSummary.AppTooOld -> {
                    keep(tenant, rec) { WidgetSnapshot(problem = ReadProblem.APP_TOO_OLD) }
                    Outcome.TOO_OLD
                }
                ParsedSummary.Unreadable -> failed(tenant, rec)
            }
            DeviceApi.StateResult.Unchanged -> {
                keep(tenant, rec) { it?.copy(asked = PhoneSummaryParser.INCLUDE, readAt = clock(), readTick = ticks(), boot = boot(), problem = ReadProblem.NONE) }
                Outcome.UNCHANGED
            }
            // A proxy, or a server just starting, answers 404 too. Only the
            // server's own word that it does not serve this empties the widget.
            DeviceApi.StateResult.NotServed -> {
                val asked = readConfig(tenant)
                val now = tenants.read().byId(tenant)?.device
                when {
                    now == null || !now.paired -> unpaired(tenant)
                    asked && now.servesState != true -> {
                        keep(tenant, now) { WidgetSnapshot(problem = ReadProblem.SERVER_TOO_OLD) }
                        Outcome.TOO_OLD
                    }
                    else -> failed(tenant, now)
                }
            }
            // Not a failure of the server, and nothing about what is held changed.
            is DeviceApi.StateResult.Busy -> {
                lanes[tenant]?.notBefore = ticks() + r.afterMs
                Outcome.LATER
            }
            DeviceApi.StateResult.Revoked -> {
                store.wipe(tenant)
                onRevoked(tenant)
                Outcome.REVOKED
            }
            is DeviceApi.StateResult.Failed, null -> failed(tenant, rec)
        }
    }

    private suspend fun unpaired(tenant: String): Outcome {
        store.wipe(tenant)
        return Outcome.UNPAIRED
    }

    /** What was held stays (with its own time); that it is no longer confirmed is what is recorded. */
    private suspend fun failed(tenant: String, rec: DeviceRecord): Outcome {
        keep(tenant, rec) { (it ?: WidgetSnapshot()).copy(problem = ReadProblem.UNREACHABLE) }
        return Outcome.FAILED
    }

    /**
     * Writes what a read under [rec] brought, unless that pairing ended while
     * it ran: checked under the store's lock, so an unpairing either sees this
     * write and wipes it, or is seen here and nothing is written.
     */
    private suspend fun keep(tenant: String, rec: DeviceRecord, f: (WidgetSnapshot?) -> WidgetSnapshot?) {
        store.update(tenant) { held ->
            val now = tenants.read().byId(tenant)?.device
            if (now == null || now.token != rec.token || now.deviceId != rec.deviceId) return@update null
            f(held?.takeIf { WidgetView.belongsTo(it, now) })?.copy(device = now.deviceId)
        }
    }

    /** Every server a placed widget shows, each on its own: a slow one never holds up another. */
    suspend fun refreshAll(askedAt: Long = ticks()) {
        val shown = bindings.tenantsShown(tenants.read())
        coroutineScope { shown.map { async { runCatching { refresh(it, askedAt) } } }.awaitAll() }
    }

    /** The refresh button of widget [appWidgetId]: says "Updating…" until the read is over. */
    suspend fun refreshAsked(appWidgetId: Int) {
        val t = bindings.tenantOf(appWidgetId, tenants.read()) ?: return
        asked.update { it + t }
        try {
            redrawWidgets(t)
            // Not now: say so, or the button seems to do nothing.
            var out = refresh(t)
            // Somebody is looking at it: a connection that was just waking up gets a second chance, and only one.
            if (out == Outcome.FAILED) {
                pauseFor(RETRY_MS)
                out = refresh(t)
            }
            if (out == Outcome.LATER) soon.update { it + t }
        } finally {
            asked.update { it - t }
            redrawWidgets(t)
        }
    }

    // --- what makes it read -----------------------------------------------------

    /**
     * A push from [tenant] arrived (any kind, already decrypted and attributed
     * to it). The read is a job, not a coroutine here: a push's process and
     * wake lock are gone before the network answers.
     */
    fun onPush(tenant: String, all: Tenants) {
        if (tenant !in bindings.tenantsShown(all)) return
        val lane = lanes.getOrPut(tenant) { Lane() }
        val now = ticks()
        // A phone that was offline gets a hundred at once. One job that has not
        // begun answers them all; a push that comes later than its beginning
        // gets another. (A job that never came is given up on after a while.)
        val needed = synchronized(lane) {
            lane.signalledAt = now
            (lane.jobAskedAt == Long.MIN_VALUE || now - lane.jobAskedAt > JOB_LOST_MS).also { if (it) lane.jobAskedAt = now }
        }
        if (needed) work.readSoon(tenant, now)
    }

    /**
     * The job a push asked for: a read, but no sooner than [PUSH_EVERY_MS]
     * after the last one began, and always one that begins after the last push.
     */
    suspend fun readForPush(tenant: String, askedAt: Long): Outcome {
        val lane = lanes.getOrPut(tenant) { Lane() }
        while (true) {
            val asked = synchronized(lane) { maxOf(askedAt.coerceAtMost(ticks()), lane.signalledAt) }
            val since = lane.startedAt
            if (since > asked) break
            val wait = if (since == Long.MIN_VALUE) 0 else since + PUSH_EVERY_MS - ticks()
            if (wait <= 0) break
            pauseFor(wait)
        }
        // From here on a push asks for another job: this one's read may be too early for it.
        val asked = synchronized(lane) {
            lane.jobAskedAt = Long.MIN_VALUE
            maxOf(askedAt.coerceAtMost(ticks()), lane.signalledAt)
        }
        return refresh(tenant, asked)
    }

    /** The app opened or came back to the front. */
    fun onAppOpened() {
        if (bindings.placed().isEmpty()) return
        scope.launch { runCatching { refreshAll() } }
    }

    /** The 15 minute job. */
    suspend fun onPeriodicJob() {
        // Also with none placed: the last one may have gone while the phone was
        // offline, and its server must still hear that no signal is wanted.
        prune()
        syncCapabilities()
        if (bindings.placed().isNotEmpty()) refreshAll()
    }

    /**
     * The phone's clock or time zone was set: the times drawn are wrong, and
     * the redraw that was waiting counts by the old clock.
     */
    suspend fun onClockSet() {
        val placed = bindings.placed()
        if (placed.isEmpty()) return
        redrawWidgets()
        val left = placed.map { view(it) }.filter { it.state == WidgetView.State.READY && !it.old }
            .minOfOrNull { WidgetView.OLD_AFTER_MS - (it.now - it.readAt) } ?: return
        work.redrawWhenOld(left.coerceIn(0, WidgetView.OLD_AFTER_MS))
    }

    /** Widgets were added, removed, or shown another server; [read]: some may show one that was not read yet. */
    suspend fun onWidgetsChanged(read: Boolean = true) {
        prune()
        redrawWidgets()
        // For every server, so one that lost its last widget stops being asked for the silent signal.
        syncCapabilities()
        if (read) refreshAll()
    }

    /** [tenant] was just paired. */
    suspend fun onPaired(tenant: String) {
        if (tenant !in bindings.tenantsShown(tenants.read())) return
        redrawWidgets(tenant)
        refresh(tenant)
    }

    /** Whether some placed widget shows [tenant]: only then does it advertise the silent signal. */
    suspend fun isShown(tenant: String): Boolean = tenant in bindings.tenantsShown(tenants.read())

    private suspend fun syncCapabilities() {
        tenants.read().all.filter { it.device.paired }.forEach { runCatching { advertise(it.id) } }
    }

    // --- forgetting ---------------------------------------------------------------

    /** [tenant]'s pairing ended or the server was removed: what was read of it goes, and its widgets say so. */
    suspend fun forget(tenant: String) {
        notes.forget(tenant)
        drafts.remove(tenant)
        store.wipe(tenant)
        redrawWidgets()
    }

    /** Keeps nothing of a server no widget shows, and nothing of a widget that is gone. */
    private suspend fun prune() {
        bindings.prune()
        store.keepOnly(bindings.tenantsShown(tenants.read()))
    }

    // --- acting -------------------------------------------------------------------

    private val _messages = MutableStateFlow<Map<String, StepUpStep>>(emptyMap())

    /** Where each message to a chief is, by the key the New task screen gave it. In this process only. */
    val messages: StateFlow<Map<String, StepUpStep>> = _messages.asStateFlow()

    private val notes = AnswerNotes()

    /** What was typed as a new task and not sent, by server. In this process only: never on disk. */
    val drafts = ConcurrentHashMap<String, String>()

    /**
     * The step-up screen reports on a tap from a widget or the New task screen.
     * 🔴 It is called in the middle of a send, so nothing here may throw: a full
     * disk or a failing Keystore must not take the app down with the answer.
     */
    fun onStep(tenant: String, key: String, step: StepUpStep) {
        val ask = AnswerKey.askOf(key)
        if (ask == null) {
            // Here and not only on the screen: it may be gone by the time the message has arrived.
            if (step is StepUpStep.Ended && step.outcome == AskOutcome.Done) drafts.remove(tenant)
            _messages.update { it + (key to step) }
        } else {
            notes[tenant] = noteOf(ask, step)
        }
        scope.launch {
            if (ask != null) {
                contained("note") { store.update(tenant) { withNote(tenant, it) } }
                contained("redraw") { redrawWidgets(tenant) }
            }
            val settled = step is StepUpStep.Ended && step.outcome !is AskOutcome.Failed
            if (settled) contained("read") { refresh(tenant) }
        }
    }

    private suspend fun contained(what: String, f: suspend () -> Unit) {
        try {
            f()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "after a step: $what failed: ${e::class.simpleName}")
        }
    }

    private fun noteOf(ask: Long, step: StepUpStep): AnswerNote? =
        when (step) {
            StepUpStep.Sending -> AnswerNote(ask, AnswerNote.State.SENDING, at = clock())
            StepUpStep.Cancelled -> null
            is StepUpStep.Ended -> when (val o = step.outcome) {
                AskOutcome.Done -> AnswerNote(ask, AnswerNote.State.SENT, at = clock())
                is AskOutcome.Gone -> AnswerNote(ask, AnswerNote.State.GONE, o.message, clock())
                is AskOutcome.Failed -> AnswerNote(ask, AnswerNote.State.FAILED, o.message, clock())
            }
        }

    /** The New task screen has shown [key]'s end: forget it. */
    fun messageSeen(key: String) = _messages.update { it - key }

    companion object {
        private const val TAG = "MusterWidget"

        /** Reads that pushes ask for begin at least this far apart, per server. */
        const val PUSH_EVERY_MS = 10_000L

        /** The most reads of one server in a minute, for whatever reason: a third of what muster allows the phone. */
        const val READS_A_MINUTE = 20
        private const val MINUTE_MS = 60_000L

        /** How long a drawing takes, generously, and how long keeping its layout number does ([views]). */
        const val DRAWING_MS = 400L
        const val KEEPING_MS = 300L

        /** Between a tap on Refresh that failed and its one repetition. */
        const val RETRY_MS = 2_000L
        private const val JOB_LOST_MS = 120_000L

        fun from(context: Context): WidgetCenter? = (context.applicationContext as? WidgetHost)?.widgets
    }
}

/** How a widget's answer names itself to the step-up screen and back. */
internal object AnswerKey {
    private val shape = Regex("^widget-ask:([1-9][0-9]{0,18})$")

    fun of(ask: Long) = "widget-ask:$ask"

    fun askOf(key: String): Long? = shape.matchEntire(key)?.groupValues?.get(1)?.toLongOrNull()
}
