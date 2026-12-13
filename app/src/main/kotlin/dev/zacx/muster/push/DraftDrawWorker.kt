package dev.zacx.muster.push

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zacx.muster.MusterApp
import dev.zacx.muster.core.model.DraftCardCodec
import dev.zacx.muster.core.model.PayloadV2
import dev.zacx.muster.core.model.PayloadV2Parser
import dev.zacx.muster.core.model.Push
import dev.zacx.muster.core.net.DeviceApi
import dev.zacx.muster.core.net.DraftFetch
import dev.zacx.muster.feature.notify.AndroidNotifier
import dev.zacx.muster.feature.notify.Channels
import dev.zacx.muster.feature.notify.DraftPicture
import dev.zacx.muster.tenants.notifyTenant
import java.util.concurrent.TimeUnit

/**
 * Reads an officer draft's card's draft and redraws the card
 * (AndroidNotifier.showDrawn), as EXPEDITED WORK: the push arrives with a
 * short wake lock that ends when onMessage returns, and in Doze the app has
 * no network until a window — a fetch launched from onMessage would mostly
 * die or fail, leaving the card on its fallback. WorkManager keeps the job
 * past the push's process, runs it once there is a network (expedited while
 * the app has quota, as ordinary work after), and retries a muster it could
 * not reach. Fails closed as before: every way it does not draw the draft
 * leaves the card with no button (or draws the fallback).
 *
 * One job per notification ([DraftDraw.uniqueName]: tenant and tag), a newer
 * push of the tag REPLACING the older job — and showDrawn draws only for the
 * load key its own push posted, so a job that was already running cannot
 * redraw over a newer push either.
 */
class DraftDrawWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = MusterApp.from(applicationContext)
        val tenantId = inputData.getString(DraftDraw.TENANT) ?: return Result.failure()
        val tag = inputData.getString(DraftDraw.TAG) ?: return Result.failure()
        val key = inputData.getString(DraftDraw.KEY) ?: return Result.failure()
        val payload = DraftDraw.payload(inputData) ?: return Result.failure()
        val t = app.tenants.read().byId(tenantId) ?: return Result.failure()
        val notifier = app.notifierFor(t)
        val askId = payload.ask?.id ?: return Result.failure()
        val draft = payload.draft ?: return Result.failure()
        val origin = t.device.origin
        val token = t.device.token
        if (origin == null || token == null) {
            notifier.showDrawn(tag, key, payload, null)
            return Result.success()
        }
        return when (val o = runCatching { DraftFetch.fetchOutcome(DeviceApi(origin), token, askId, draft) }.getOrNull()) {
            is DraftFetch.Outcome.Fetched -> {
                val f = o.draft
                val picture = f.images.firstOrNull()?.let { DraftPicture.decode(it) }
                val drawn = if (f.images.isNotEmpty() && picture == null) null else AndroidNotifier.DrawnDraft(f.body, picture, f.shown)
                notifier.showDrawn(tag, key, payload, drawn)
                Result.success()
            }
            DraftFetch.Outcome.Unreachable, null ->
                if (runAttemptCount + 1 < DraftDraw.MAX_ATTEMPTS) {
                    Result.retry()
                } else {
                    notifier.showDrawn(tag, key, payload, null)
                    Result.success()
                }
            DraftFetch.Outcome.Refused -> {
                notifier.showDrawn(tag, key, payload, null)
                Result.success()
            }
        }
    }

    /** Before Android 12 expedited work runs as a foreground service, which needs a notification: a silent one. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val app = MusterApp.from(applicationContext)
        val t = inputData.getString(DraftDraw.TENANT)?.let { app.tenants.read().byId(it) }
        val tenant = t?.notifyTenant()
        val channel = tenant?.let {
            Channels.ensure(applicationContext, it)
            it.channel(Channels.forType("attention"))
        } ?: Channels.ASKS
        val n = NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(dev.zacx.muster.feature.notify.R.drawable.ic_stat_muster)
            .setContentTitle("Loading a draft to review")
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        // Only Android 11 (minSdk 30) asks for this: from 12, expedited work
        // runs as a job and never as a foreground service.
        return ForegroundInfo(DraftDraw.FOREGROUND_ID, n)
    }
}

/** The draft-drawing job's request and its input. */
object DraftDraw {
    const val TENANT = "tenant"
    const val TAG = "tag"
    const val KEY = "key"
    const val PAYLOAD = "payload"

    /** Attempts while muster cannot be reached, then the fallback. */
    const val MAX_ATTEMPTS = 3

    const val FOREGROUND_ID = 0x6d7364

    fun uniqueName(tenant: String, tag: String) = "muster-draft-draw:$tenant:$tag"

    /** The job for the card [payload] under [tag] of [tenant], or null when it is not a draft card. */
    fun request(tenant: String, tag: String, key: String, payload: PayloadV2): OneTimeWorkRequest? {
        val bytes = DraftCardCodec.encode(payload) ?: return null
        val data = Data.Builder()
            .putString(TENANT, tenant)
            .putString(TAG, tag)
            .putString(KEY, key)
            .putByteArray(PAYLOAD, bytes)
            .build()
        return OneTimeWorkRequestBuilder<DraftDrawWorker>()
            .setInputData(data)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
    }

    /** The card the job draws, read back through the push's own parser. */
    fun payload(d: Data): PayloadV2? =
        d.getByteArray(PAYLOAD)?.let { (PayloadV2Parser.parse(it) as? Push.Show)?.payload }?.takeIf { it.draft != null && it.ask != null }

    fun enqueue(wm: WorkManager, tenant: String, tag: String, key: String, payload: PayloadV2): Boolean {
        val r = request(tenant, tag, key, payload) ?: return false
        wm.enqueueUniqueWork(uniqueName(tenant, tag), ExistingWorkPolicy.REPLACE, r)
        return true
    }
}
