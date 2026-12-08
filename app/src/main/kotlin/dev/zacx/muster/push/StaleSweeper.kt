package dev.zacx.muster.push

import android.os.SystemClock
import dev.zacx.muster.core.auth.TenantRecord
import dev.zacx.muster.core.auth.Tenants
import dev.zacx.muster.core.net.DeviceApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * When the app opens or comes to the front, each paired server is asked which
 * of its attention notifications this phone still shows are settled, and
 * those are withdrawn (feature/notify StaleSweep, AndroidNotifier.sweepStale;
 * muster `POST /api/device/push/stale-tags`). The backstop for a withdrawal
 * push that was lost both times muster sent it.
 *
 * - Every PAIRED tenant, each with its own credential to its own origin
 *   ([DeviceRecord.origin][dev.zacx.muster.core.auth.DeviceRecord.origin], the
 *   credential's pin), and only that tenant's notifications.
 * - Throttled: a tenant is swept at most once per [minGapMs] (the browser's
 *   worker: once per 10 seconds), on the monotonic clock, so flipping between
 *   apps does not ask on every resume.
 * - 🔴 SILENT AND HARMLESS ON FAILURE: no network, a refusal (401, 403, 404 on
 *   an older muster), a 5xx or an unreadable answer is "no answer", and no
 *   answer withdraws nothing ([answer]). A failure is never retried here, and
 *   it never unpairs: the background job and the push registrar own that.
 *
 * One per activity; [onForeground] is called on the main thread.
 */
class StaleSweeper(
    private val tenants: suspend () -> Tenants,
    /** Sweeps one tenant (blocking: network, then the notification manager). */
    private val sweep: (TenantRecord) -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val minGapMs: Long = MIN_GAP_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val last = HashMap<String, Long>()

    suspend fun onForeground() {
        val all = runCatching { tenants().all }.getOrNull() ?: return
        for (t in all) {
            if (t.device.token == null || t.device.origin == null) continue
            val at = now()
            val prev = last[t.id]
            if (prev != null && at - prev < minGapMs) continue
            last[t.id] = at
            withContext(io) { runCatching { sweep(t) } }
        }
    }

    companion object {
        /** At most one sweep of a tenant per 10 seconds, as the browser's worker. */
        const val MIN_GAP_MS = 10_000L

        /**
         * The server's answer for [tags] through [api] with [token]: its stale
         * list on a 2xx it could read, else null (withdraw nothing).
         */
        fun answer(api: DeviceApi, token: String, tags: List<String>): List<String>? =
            when (val r = runCatching { api.staleTags(token, tags) }.getOrNull()) {
                is DeviceApi.Result.Ok -> r.value
                is DeviceApi.Result.Failed, DeviceApi.Result.Revoked, null -> null
            }
    }
}
