package com.naman.rupeeflow.data.email

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object GmailSyncScheduler {
    const val PREFS = "rupeeflow_gmail"
    const val ACCOUNT_KEY = "connected_account"
    const val LAST_SYNC_KEY = "last_sync_at"
    const val LAST_SYNC_ATTEMPT_KEY = "last_sync_attempt_at"
    const val LAST_SYNC_ERROR_KEY = "last_sync_error"
    const val AUTH_EXPIRED_KEY = "auth_expired"
    const val LAST_EMAIL_TXN_KEY = "last_email_txn_at"
    const val LAST_SMS_TXN_KEY = "last_sms_txn_at"
    private const val UNIQUE_WORK = "rupeeflow_hdfc_gmail_sync"
    private const val INITIAL_WORK = "rupeeflow_hdfc_gmail_initial_sync"
    private const val IMMEDIATE_WORK = "rupeeflow_hdfc_gmail_immediate_sync"
    private const val SESSION_KEY = "connection_session"
    private const val SCAN_QUERY = "scan_query"
    private const val SCAN_STARTED = "scan_started"
    private const val SCAN_PAGE = "scan_page"

    data class Scan(val query: String, val startedAt: Long, val pageToken: String?)

    fun connectionSession(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SESSION_KEY, "legacy").orEmpty()

    fun connect(context: Context, account: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(ACCOUNT_KEY, account)
            .putString(SESSION_KEY, java.util.UUID.randomUUID().toString())
            .remove(LAST_SYNC_KEY).remove(SCAN_QUERY).remove(SCAN_STARTED).remove(SCAN_PAGE)
            .remove(LAST_SYNC_ERROR_KEY).putBoolean(AUTH_EXPIRED_KEY, false).apply()
        schedule(context)
    }

    fun loadScan(context: Context): Scan? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val query = prefs.getString(SCAN_QUERY, null) ?: return null
        return Scan(query, prefs.getLong(SCAN_STARTED, 0L), prefs.getString(SCAN_PAGE, null))
    }

    fun saveScan(context: Context, scan: Scan) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SCAN_QUERY, scan.query).putLong(SCAN_STARTED, scan.startedAt)
            .putString(SCAN_PAGE, scan.pageToken).apply()
    }

    fun clearScan(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(SCAN_QUERY).remove(SCAN_STARTED).remove(SCAN_PAGE).apply()
    }

    fun isConnected(context: Context): Boolean = !getConnectedAccount(context).isNullOrBlank()

    fun getConnectedAccount(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(ACCOUNT_KEY, null)
            ?.takeIf { it.isNotBlank() }

    fun getLastSyncTimestamp(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(LAST_SYNC_KEY, 0L)

    fun getLastSyncError(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(LAST_SYNC_ERROR_KEY, null)
            ?.takeIf { it.isNotBlank() }

    fun isAuthExpired(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(AUTH_EXPIRED_KEY, false)

    fun getLastEmailTxnTimestamp(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(LAST_EMAIL_TXN_KEY, 0L)

    fun getLastSmsTxnTimestamp(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(LAST_SMS_TXN_KEY, 0L)

    fun recordSyncCompleted(context: Context, timestamp: Long = System.currentTimeMillis()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(LAST_SYNC_KEY, timestamp)
            .putLong(LAST_SYNC_ATTEMPT_KEY, timestamp)
            .putBoolean(AUTH_EXPIRED_KEY, false)
            .remove(LAST_SYNC_ERROR_KEY)
            .remove(SCAN_QUERY).remove(SCAN_STARTED).remove(SCAN_PAGE)
            .apply()
    }

    fun recordSyncError(context: Context, errorMessage: String, authExpired: Boolean = false) {
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(LAST_SYNC_ATTEMPT_KEY, now)
            .putString(LAST_SYNC_ERROR_KEY, errorMessage.take(240))
            .putBoolean(AUTH_EXPIRED_KEY, authExpired)
            .apply()
    }

    fun recordEmailTransactionDetected(context: Context, timestamp: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = prefs.getLong(LAST_EMAIL_TXN_KEY, 0L)
        if (timestamp >= prev) {
            prefs.edit().putLong(LAST_EMAIL_TXN_KEY, timestamp).apply()
        }
    }

    fun recordSmsTransactionDetected(context: Context, timestamp: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = prefs.getLong(LAST_SMS_TXN_KEY, 0L)
        if (timestamp >= prev) {
            prefs.edit().putLong(LAST_SMS_TXN_KEY, timestamp).apply()
        }
    }

    fun clearAuthError(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(AUTH_EXPIRED_KEY, false)
            .remove(LAST_SYNC_ERROR_KEY)
            .apply()
    }

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val initial = OneTimeWorkRequestBuilder<HdfcGmailSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            INITIAL_WORK, ExistingWorkPolicy.KEEP, initial
        )
        val request = PeriodicWorkRequestBuilder<HdfcGmailSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_WORK, ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }

    fun triggerImmediateSync(context: Context) {
        if (!isConnected(context)) return
        val request = OneTimeWorkRequestBuilder<HdfcGmailSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK, ExistingWorkPolicy.KEEP, request
        )
    }

    fun scheduleIfConnected(context: Context) {
        if (isConnected(context)) schedule(context)
    }

    fun disconnect(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(ACCOUNT_KEY)
            .putString(SESSION_KEY, java.util.UUID.randomUUID().toString())
            .remove(SCAN_QUERY).remove(SCAN_STARTED).remove(SCAN_PAGE)
            .remove(LAST_SYNC_KEY)
            .remove(LAST_SYNC_ATTEMPT_KEY)
            .remove(LAST_SYNC_ERROR_KEY)
            .remove(AUTH_EXPIRED_KEY)
            .apply()
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK)
        WorkManager.getInstance(context).cancelUniqueWork(INITIAL_WORK)
        WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE_WORK)
    }
}
