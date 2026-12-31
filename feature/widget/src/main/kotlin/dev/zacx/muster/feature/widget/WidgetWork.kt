package dev.zacx.muster.feature.widget

import android.content.Context
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** The widget's two one-off jobs. The periodic one is the app's own (refresh/BackgroundRefresh). */
open class WidgetWork(private val context: Context) {
    /**
     * Reads [tenant] as soon as there is a network, for a push. A job that is
     * running may have read too early, so this one follows it. How often pushes
     * ask for one, and how far apart the reads are: [WidgetCenter.onPush] and
     * [WidgetCenter.readForPush].
     */
    open fun readSoon(tenant: String, askedAt: Long) {
        WorkManager.getInstance(context).enqueueUniqueWork(readName(tenant), ExistingWorkPolicy.APPEND_OR_REPLACE, readRequest(tenant, askedAt))
    }

    /** Reads [tenant] in [inMs]: the pause that muster asked for, or that leaves room for an answer. The last word wins. */
    open fun readLater(tenant: String, inMs: Long) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "muster-widget-later:$tenant", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WidgetReadWorker>()
                .setInputData(Data.Builder().putString(TENANT, tenant).putBoolean(LATER, true).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(inMs + 1_000L, TimeUnit.MILLISECONDS).build(),
        )
    }

    /**
     * Draws the widgets once more in [inMs], when what they show has become old, with no
     * network needed: a phone in airplane mode must not go on looking current.
     * Each good read pushes it out again, so it normally never runs.
     */
    open fun redrawWhenOld(inMs: Long) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            OLD_NAME, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WidgetOldWorker>()
                .setInitialDelay(inMs + 60_000L, TimeUnit.MILLISECONDS).build(),
        )
    }

    companion object {
        const val OLD_NAME = "muster-widget-old"
        const val TENANT = "tenant"
        const val ASKED_AT = "asked_at"
        const val LATER = "later"

        /** Attempts of one read while its server cannot be reached; after that the 15 minute job. */
        const val MAX_ATTEMPTS = 3

        fun readName(tenant: String) = "muster-widget-read:$tenant"

        /**
         * Expedited from Android 12 only. On 11 expedited work is a foreground
         * service with a notification, and the silent signal draws nothing.
         */
        fun readRequest(tenant: String, askedAt: Long): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<WidgetReadWorker>()
                .setInputData(Data.Builder().putString(TENANT, tenant).putLong(ASKED_AT, askedAt).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
    }
}

class WidgetReadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val center = WidgetCenter.from(applicationContext) ?: return Result.success()
        val tenant = inputData.getString(WidgetWork.TENANT) ?: return Result.success()
        // Always by the way of a push, a rerun too: Android may have stopped the
        // first run while it waited, and only this way ends that job's claim to
        // answer the pushes that come. A rerun is asked for now, not when the first was.
        val first = runAttemptCount == 0 && !inputData.getBoolean(WidgetWork.LATER, false)
        val out = center.readForPush(tenant, if (first) inputData.getLong(WidgetWork.ASKED_AT, 0) else Long.MAX_VALUE)
        return if (out == WidgetCenter.Outcome.FAILED && runAttemptCount + 1 < WidgetWork.MAX_ATTEMPTS) Result.retry() else Result.success()
    }
}

/** Draws what is held once more ([WidgetWork.redrawWhenOld]). Reads nothing. */
class WidgetOldWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        WidgetCenter.from(applicationContext)?.redrawWidgets()
        return Result.success()
    }
}
