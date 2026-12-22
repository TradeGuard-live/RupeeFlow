package com.naman.rupeeflow.data.shared

import android.content.Context
import androidx.work.*
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import java.util.concurrent.TimeUnit

class SharedSyncWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        if(!SharedFirebase.configured()) return Result.success()
        val firebase = SharedFirebase.get(applicationContext)
        if(firebase.auth.currentUser?.isEmailVerified != true) return Result.success()
        return if(SharedRepository(firebase,RupeeFlowDatabase.getDatabase(applicationContext)).synchronize()) Result.retry() else Result.success()
    }
    companion object {
        fun schedule(context: Context) {
            val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            WorkManager.getInstance(context).enqueueUniqueWork("shared-group-sync",ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<SharedSyncWorker>().setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("shared-group-sync-recovery",ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SharedSyncWorker>(15,TimeUnit.MINUTES).setConstraints(constraints).build())
        }
    }
}
