package org.lineageos.pcfiles.cloud

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.lineageos.pcfiles.core.CancelToken
import org.lineageos.pcfiles.services

/** Syncs one offline folder (input [KEY_ID]) when WorkManager's constraints hold: unmetered network, and the charger if asked. */
class OfflineWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    private val cancel = CancelToken()

    override fun doWork(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.failure()
        val isDone = applicationContext.services.offline.runSync(id, cancel)
        return if (isDone) Result.success() else Result.retry()
    }

    override fun onStopped() = cancel.cancel()

    companion object {
        const val KEY_ID = "id"
    }
}
