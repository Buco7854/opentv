package com.buco7854.opentv.maintenance

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters

/** Lazy for the same reason as the download factory: WorkManager can ask before the graph exists. */
class MaintenanceWorkerFactory(
    private val maintenance: () -> CatalogMaintenance,
    private val scheduler: () -> MaintenanceScheduler,
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? =
        if (workerClassName == CatalogMaintenanceWorker::class.java.name) {
            CatalogMaintenanceWorker(appContext, workerParameters, maintenance(), scheduler())
        } else {
            null
        }
}
