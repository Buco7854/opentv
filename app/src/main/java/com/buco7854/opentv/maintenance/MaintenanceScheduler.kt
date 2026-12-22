package com.buco7854.opentv.maintenance

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Persists the next maintenance wake in WorkManager, so it survives process death and
 * reboots. Two unique works exist: one on any connection and one waiting for an
 * unmetered network. Each run executes everything currently eligible, then reschedules.
 */
class MaintenanceScheduler(
    context: Context,
    private val maintenance: CatalogMaintenance,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val workManager by lazy { WorkManager.getInstance(context) }

    /**
     * Re-plans from current settings and catalog timestamps. Skipped while a job holds the
     * lock: replacing its work would cancel it, and every job reschedules when it ends.
     */
    suspend fun reschedule(deferMs: Long = 0, initial: Boolean = false, workerTags: Set<String> = emptySet()) {
        if (workerTags.isEmpty() && maintenance.busy) return
        val plan = maintenance.plan()
        // Starting this process may itself be WorkManager waking an existing job.
        // Keep it alive, then append its next wake rather than cancelling the worker.
        fun policy(name: String) = when {
            name in workerTags -> ExistingWorkPolicy.APPEND_OR_REPLACE
            initial || workerTags.isNotEmpty() -> ExistingWorkPolicy.KEEP
            else -> ExistingWorkPolicy.REPLACE
        }
        enqueue(ANY_NETWORK_WORK, plan.anyNetworkAtMs, NetworkType.CONNECTED, deferMs, policy(ANY_NETWORK_WORK))
        enqueue(UNMETERED_WORK, plan.unmeteredAtMs, NetworkType.UNMETERED, deferMs, policy(UNMETERED_WORK))
    }

    private fun enqueue(name: String, atMs: Long?, network: NetworkType, deferMs: Long, policy: ExistingWorkPolicy) {
        if (atMs == null) {
            if (policy == ExistingWorkPolicy.REPLACE) workManager.cancelUniqueWork(name)
            return
        }
        val delayMs = maxOf(atMs - nowMs(), deferMs, 0L)
        val request = OneTimeWorkRequestBuilder<CatalogMaintenanceWorker>()
            .addTag(name)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(network)
                    // Devices without a battery (televisions) always satisfy this.
                    .setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .build()
        workManager.enqueueUniqueWork(name, policy, request)
    }

    companion object {
        const val ANY_NETWORK_WORK = "catalog-maintenance"
        const val UNMETERED_WORK = "catalog-maintenance-unmetered"
        /** How long scheduled work yields to an active player before checking again. */
        const val PLAYBACK_DEFER_MS = 15L * 60 * 1000
    }
}

class CatalogMaintenanceWorker(
    context: Context,
    params: WorkerParameters,
    private val maintenance: CatalogMaintenance,
    private val scheduler: MaintenanceScheduler,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val outcome = maintenance.runDue()
        val deferMs = if (outcome == ScheduledRunOutcome.DEFERRED_FOR_PLAYBACK) {
            MaintenanceScheduler.PLAYBACK_DEFER_MS
        } else {
            0L
        }
        // Failures are already recorded in per-playlist backoff, which the plan honours;
        // WorkManager's own retry would ignore it and retry every playlist together.
        scheduler.reschedule(deferMs, workerTags = tags)
        return Result.success()
    }
}
