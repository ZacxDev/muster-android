package dev.zacx.muster.feature.widget

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.TenantRepository
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.model.AskOutcome
import dev.zacx.muster.core.model.ParsedSummary
import dev.zacx.muster.core.model.PhoneSummaryParser
import dev.zacx.muster.core.net.DeviceApi
import dev.zacx.muster.feature.stepup.StepUpStep
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
) {
    /** One server's reads. */
    private class Lane {
        val mutex = Mutex()

        @Volatile var startedAt = Long.MIN_VALUE
    }

    private val lanes = ConcurrentHashMap<String, Lane>()
    private val changes = MutableStateFlow(0L)
    private val asked = MutableStateFlow<Set<String>>(emptySet())

    enum class Outcome { NOT_PLACED, UNPAIRED, COVERED, FRESH, UNCHANGED, REVOKED, TOO_OLD, FAILED }

    // --- what a widget shows ----------------------------------------------------

    suspend fun view(appWidgetId: Int): WidgetView {
        val all = tenants.read()
        val t = bindings.tenantOf(appWidgetId, all)
        return WidgetView.of(
            all, t, t?.let { store.read(it) }, clock(), refreshing = t != null && t in asked.value,
            sendUnknown = context.getString(R.string.widget_send_unknown),
        )
    }

    /** [view], again whenever something it is made of changed. */
    fun views(appWidgetId: Int): Flow<WidgetView> = changes.map { view(appWidgetId) }.distinctUntilChanged()

    suspend fun tenantsNow(): Tenants = tenants.read()

    fun openIntent(tenant: String?, path: String?): Intent = open(tenant, path)

    /** Draws the widgets of [tenant] again (all of them: null). */
    suspend fun redrawWidgets(tenant: String? = null) {
        changes.update { it + 1 }
        val ids = if (tenant == null) bindings.placed() else bindings.widgetsOf(tenant, tenants.read())
        if (ids.isNotEmpty()) redraw(ids)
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
            lane.startedAt = ticks()
            val out = read(tenant)
            Log.i(TAG, "summary read: $out")
            redrawWidgets(tenant)
            if (out == Outcome.FRESH || out == Outcome.UNCHANGED) work.redrawWhenOld()
            out
        }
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
                            body = r.body, etag = r.etag, readAt = now,
                            skew = p.summary.asOf?.let { now - it.toEpochMilli() } ?: 0,
                            // The outcome of an answer stands until its question is gone from the summary.
                            note = old?.note?.takeIf { n ->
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
                keep(tenant, rec) { it?.copy(readAt = clock(), problem = ReadProblem.NONE) }
                Outcome.UNCHANGED
            }
            DeviceApi.StateResult.NotServed -> {
                keep(tenant, rec) { WidgetSnapshot(problem = ReadProblem.SERVER_TOO_OLD) }
                Outcome.TOO_OLD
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
            refresh(t)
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
        if (tenant in bindings.tenantsShown(all)) work.readSoon(tenant, ticks())
    }

    /** The app opened or came back to the front. */
    fun onAppOpened() {
        if (bindings.placed().isEmpty()) return
        scope.launch { runCatching { refreshAll() } }
    }

    /** The 15 minute job. */
    suspend fun onPeriodicJob() {
        if (bindings.placed().isEmpty()) return
        prune()
        syncCapabilities()
        refreshAll()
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
        store.wipe(tenant)
        redrawWidgets()
    }

    /** Keeps nothing of a server no widget shows. */
    private suspend fun prune() = store.keepOnly(bindings.tenantsShown(tenants.read()))

    // --- acting -------------------------------------------------------------------

    private val _messages = MutableStateFlow<Map<String, StepUpStep>>(emptyMap())

    /** Where each message to a chief is, by the key the New task screen gave it. In this process only. */
    val messages: StateFlow<Map<String, StepUpStep>> = _messages.asStateFlow()

    /** The step-up screen reports on a tap from a widget or the New task screen. */
    fun onStep(tenant: String, key: String, step: StepUpStep) {
        val ask = AnswerKey.askOf(key)
        if (ask == null) _messages.update { it + (key to step) }
        scope.launch {
            if (ask != null) {
                noteAnswer(tenant, ask, step)
                redrawWidgets(tenant)
            }
            val settled = step is StepUpStep.Ended && step.outcome !is AskOutcome.Failed
            if (settled) refresh(tenant)
        }
    }

    private suspend fun noteAnswer(tenant: String, ask: Long, step: StepUpStep) {
        val note = when (step) {
            StepUpStep.Sending -> AnswerNote(ask, AnswerNote.State.SENDING, at = clock())
            StepUpStep.Cancelled -> null
            is StepUpStep.Ended -> when (val o = step.outcome) {
                AskOutcome.Done -> AnswerNote(ask, AnswerNote.State.SENT, at = clock())
                is AskOutcome.Gone -> AnswerNote(ask, AnswerNote.State.GONE, o.message, clock())
                is AskOutcome.Failed -> AnswerNote(ask, AnswerNote.State.FAILED, o.message, clock())
            }
        }
        store.update(tenant) { it?.copy(note = note) }
    }

    /** The New task screen has shown [key]'s end: forget it. */
    fun messageSeen(key: String) = _messages.update { it - key }

    companion object {
        private const val TAG = "MusterWidget"

        fun from(context: Context): WidgetCenter? = (context.applicationContext as? WidgetHost)?.widgets
    }
}

/** How a widget's answer names itself to the step-up screen and back. */
internal object AnswerKey {
    private val shape = Regex("^widget-ask:([1-9][0-9]{0,18})$")

    fun of(ask: Long) = "widget-ask:$ask"

    fun askOf(key: String): Long? = shape.matchEntire(key)?.groupValues?.get(1)?.toLongOrNull()
}
