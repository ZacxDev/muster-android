package dev.zacx.muster.refresh

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zacx.muster.MusterApp
import dev.zacx.muster.feature.push.PushRegistrar
import dev.zacx.muster.feature.shell.WebViewPrewarm
import dev.zacx.muster.push.MusterPushService
import dev.zacx.muster.shell.ShellLocalState
import dev.zacx.muster.tenants.refreshAllTenants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * What "background refresh" can honestly do for this app, and nothing more.
 *
 * muster's pages need the session cookie, which lives in the WebView and
 * which native code never reads (docs/design/android.md, "The shell"). The
 * device credential opens `/api/device/...` only, and none of those routes is
 * a page or anything the WebView caches. And a WebView renders nothing in
 * the background. So no job can make the PAGE fresher while the app is
 * closed. What one can do:
 *
 * 1. **Keep the pairings current**: read each paired server's `/api/device/config` with its device
 *    credential (one small GET), so a pairing muster ended is forgotten and
 *    its push registration dropped while the app is closed.
 * 2. **Keep Chromium warm**: start the WebView provider in this process
 *    ([WebViewPrewarm]), so an open while the process is still cached is a
 *    warm start, not a cold one. Android decides how long a cached process
 *    lives; nothing here keeps it alive.
 * 3. **Keep the home screen widget current** ([widgets]), only while one is
 *    placed: each server a widget shows is asked for its summary once
 *    (feature/widget WidgetCenter), to catch a push that was missed. After 1,
 *    so an ended pairing is never read again.
 * 4. **Keep each server's branding current** ([branding], LAST, after 1
 *    to 3, so a slow server's branding can never delay a revocation): its
 *    `/api/instance` name and logo, no read while the last answer's
 *    Cache-Control (or a failure's back-off) holds (TenantBranding). Public
 *    routes, no credential. It runs whatever the outcome, and a failure in
 *    it changes nothing else.
 *
 * Both only while the phone is paired. Unpaired (or muster ended the
 * pairing on this run), there is nothing to read: the job cancels itself
 * ([onNotPaired]; on a revocation the registrar's forget has already
 * deleted the picture and cancelled it, [ShellLocalState.forget]) and starts
 * no Chromium.
 *
 * The page itself is refreshed in place when the app opens: the last frame
 * (ShellSnapshot) shows at once and the live page replaces it.
 */
class BackgroundRefresh(
    private val refreshConfig: suspend () -> PushRegistrar.ConfigResult,
    private val onRevoked: suspend () -> Unit,
    private val onNotPaired: suspend () -> Unit,
    private val prewarm: suspend () -> Unit,
    private val branding: suspend () -> Unit = {},
    private val widgets: suspend () -> Unit = {},
) {
    enum class Outcome { CONFIG_READ, NOT_PAIRED, REVOKED, CONFIG_FAILED }

    suspend fun run(): Outcome {
        val outcome = when (runCatching { refreshConfig() }.getOrNull()) {
            is PushRegistrar.ConfigResult.Register, PushRegistrar.ConfigResult.NoPush -> Outcome.CONFIG_READ
            PushRegistrar.ConfigResult.NotPaired -> Outcome.NOT_PAIRED
            PushRegistrar.ConfigResult.Revoked -> Outcome.REVOKED
            is PushRegistrar.ConfigResult.Failed, null -> Outcome.CONFIG_FAILED
        }
        when (outcome) {
            // Still paired (a failure is not a revocation): warm Chromium for the next open.
            Outcome.CONFIG_READ, Outcome.CONFIG_FAILED -> prewarm()
            Outcome.REVOKED -> { onRevoked(); onNotPaired() }
            Outcome.NOT_PAIRED -> onNotPaired()
        }
        runCatching { widgets() }
        runCatching { branding() }
        return outcome
    }
}

/** The periodic job: its name, period and constraints. */
object RefreshSchedule {
    const val NAME = "muster-background-refresh"

    /** Android's minimum period for periodic work; Doze stretches it further while the phone is idle. */
    const val PERIOD_MINUTES = 15L

    val constraints: Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED) // the config read needs the network
        .setRequiresBatteryNotLow(true) // never on a low battery
        .build()

    fun request(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<RefreshWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

    /** Schedules the job once; an existing schedule is kept (not restarted). */
    fun ensure(wm: WorkManager) {
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request())
    }

    fun cancel(wm: WorkManager) {
        wm.cancelUniqueWork(NAME)
    }
}

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = MusterApp.from(applicationContext)
        app.local.pruneStale()
        val outcome = BackgroundRefresh(
            // Every paired server, each on its own; a revoked one drops its own push instance.
            refreshConfig = {
                refreshAllTenants(app.tenants.read(), { t -> app.registrarFor(t.id).refreshConfig() }) { t ->
                    runCatching { MusterPushService.unregister(applicationContext, t.pushInstance) }
                }
            },
            onRevoked = {},
            onNotPaired = { app.local.cancelRefresh() },
            prewarm = { prewarmAndWait(applicationContext) },
            // Each server's name and logo, last: as fresh as its Cache-Control allows.
            branding = { app.branding.refreshAll(app.tenants.read()) },
            widgets = { app.widgets.onPeriodicJob() },
        ).run()
        android.util.Log.i("muster", "background refresh: $outcome")
        // Never a retry: the next period is the retry.
        return Result.success()
    }

    companion object {
        /** Starts Chromium and waits (at most 10 s) for it, so the job is not over before it is warm. */
        suspend fun prewarmAndWait(context: Context) {
            val warm = CompletableDeferred<Unit>()
            val started = WebViewPrewarm.start(context, onDone = { ms ->
                android.util.Log.i("muster", "background refresh: Chromium started in $ms ms")
                warm.complete(Unit)
            })
            if (!started) warm.complete(Unit) // already started in this process
            withTimeoutOrNull(10_000) { warm.await() }
        }
    }
}
