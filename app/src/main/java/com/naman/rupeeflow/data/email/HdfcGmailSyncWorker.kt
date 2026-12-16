package com.naman.rupeeflow.data.email

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential
import com.google.api.client.googleapis.extensions.android.gms.auth.UserRecoverableAuthIOException
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport
import com.google.api.client.googleapis.json.GoogleJsonResponseException
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.gmail.Gmail
import com.google.api.services.gmail.GmailScopes
import com.google.api.services.gmail.model.Message
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.sms.TransactionNotificationHelper
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HdfcGmailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        // Periodic, initial and notification-triggered workers share one cursor.
        private val syncMutex = Mutex()
    }

    override suspend fun doWork(): Result = syncMutex.withLock {
        withContext(Dispatchers.IO) { syncAccount() }
    }

    private suspend fun syncAccount(): Result {
        val account = GmailSyncScheduler.getConnectedAccount(applicationContext) ?: return Result.success()
        val session = GmailSyncScheduler.connectionSession(applicationContext)
        fun isCurrent() = account == GmailSyncScheduler.getConnectedAccount(applicationContext) &&
            session == GmailSyncScheduler.connectionSession(applicationContext)
        suspend fun checkConnection() {
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) throw CancellationException("Gmail connection changed")
        }
        try {
            val credential = GoogleAccountCredential.usingOAuth2(
                applicationContext, listOf(GmailScopes.GMAIL_READONLY)
            ).apply { selectedAccountName = account }
            val gmail = Gmail.Builder(
                GoogleNetHttpTransport.newTrustedTransport(), GsonFactory.getDefaultInstance(),
                com.google.api.client.http.HttpRequestInitializer { request ->
                    credential.initialize(request)
                    request.connectTimeout = 30_000
                    request.readTimeout = 30_000
                }
            ).setApplicationName("RupeeFlow").build()
            val app = applicationContext as? RupeeFlowApplication ?: return Result.failure()
            val coordinator = TransactionIngestionCoordinator(app.appContainer.database)
            val scan = GmailSyncScheduler.loadScan(applicationContext) ?: run {
                val started = System.currentTimeMillis()
                val lastSync = GmailSyncScheduler.getLastSyncTimestamp(applicationContext)
                val query = BankEmailSupportCatalog.buildGmailSyncQuery(lastSync.takeIf { it > 0L }?.div(1000L)) +
                    " before:${started / 1000L + 1L}"
                GmailSyncScheduler.Scan(query, started, null).also {
                    checkConnection()
                    GmailSyncScheduler.saveScan(applicationContext, it)
                }
            }
            var pageToken = scan.pageToken
            repeat(5) {
                checkConnection()
                val page = gmail.users().messages().list("me").setQ(scan.query)
                    .setMaxResults(100L).setPageToken(pageToken).execute()
                for (ref in page.messages.orEmpty()) {
                    checkConnection()
                    val message = gmail.users().messages().get("me", ref.id).setFormat("full").execute()
                    checkConnection()
                    processMessage(message, coordinator, app, account)
                }
                checkConnection()
                pageToken = page.nextPageToken
                if (pageToken.isNullOrBlank()) {
                    // Use the scan's start boundary, never its completion time.
                    GmailSyncScheduler.recordSyncCompleted(applicationContext, scan.startedAt)
                    return Result.success()
                }
                GmailSyncScheduler.saveScan(applicationContext, scan.copy(pageToken = pageToken))
            }
            // Resume remaining pages; never advance the checkpoint on a partial scan.
            return Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: UserRecoverableAuthIOException) {
            if (isCurrent()) GmailSyncScheduler.recordSyncError(applicationContext,
                "Gmail authorization expired or revoked. Please reconnect your Gmail account.", authExpired = true)
            return Result.failure()
        } catch (apiErr: GoogleJsonResponseException) {
            if (!isCurrent()) return Result.success()
            val status = apiErr.statusCode
            val reasons = apiErr.details?.errors.orEmpty().mapNotNull { it.reason }.toSet()
            val failure = GmailSyncPolicy.classify(status, reasons)
            // Page tokens can expire. Restart the same uncheckpointed time range safely.
            if (status == 400 && GmailSyncScheduler.loadScan(applicationContext)?.pageToken != null) {
                val scan = GmailSyncScheduler.loadScan(applicationContext)!!
                GmailSyncScheduler.saveScan(applicationContext, scan.copy(pageToken = null))
                return Result.retry()
            }
            GmailSyncScheduler.recordSyncError(applicationContext,
                if (failure == GmailSyncPolicy.Failure.REAUTHORIZE) "Gmail authorization rejected. Please reconnect."
                else "Gmail synchronization failed (HTTP $status).",
                authExpired = failure == GmailSyncPolicy.Failure.REAUTHORIZE)
            return if (failure == GmailSyncPolicy.Failure.RETRY) Result.retry() else Result.failure()
        } catch (_: Exception) {
            if (isCurrent()) GmailSyncScheduler.recordSyncError(applicationContext,
                "Temporary Gmail synchronization failure. Will retry.")
            return Result.retry()
        }
    }

    private suspend fun processMessage(
        message: Message,
        coordinator: TransactionIngestionCoordinator,
        app: RupeeFlowApplication,
        account: String
    ) {
        val headers = message.payload?.headers.orEmpty()
        val from = headers.firstOrNull { it.name.equals("From", true) }?.value
        val subject = headers.firstOrNull { it.name.equals("Subject", true) }?.value

        // ✅ Extract recursively from nested MIME parts (plain, HTML, multipart/*, QP, charsets)
        val mimeResult = EmailMimeExtractor.extractFromGmailMessage(message)
        val timestamp = message.internalDate ?: System.currentTimeMillis()
        val parsed = EmailParserRegistry.parseWithDiagnostics(
            fromHeader = from,
            subject = subject,
            body = mimeResult.body,
            timestamp = timestamp,
            messageId = message.id,
            discoveredMimeTypes = mimeResult.discoveredMimeTypes,
            selectedMimeType = mimeResult.selectedMimeType
        ) ?: return

        val ref = parsed.upiReferenceNumber ?: parsed.referenceNumber
        val entity = PendingTransactionEntity(
            detectedAmountPaise = parsed.amountPaise,
            detectedType = parsed.type,
            detectedBank = parsed.bankName ?: "HDFC Bank",
            detectedAccount = parsed.accountLast4,
            detectedMerchant = parsed.merchant,
            rawMerchant = parsed.merchant,
            merchantNormalized = MerchantNormalizer.normalize(parsed.merchant).takeIf(String::isNotBlank),
            detectedTitle = parsed.suggestedTitle ?: parsed.merchant,
            sourcePackage = "gmail",
            phoneNumber = parsed.phoneNumber,
            upiId = parsed.upiId,
            referenceNumber = ref,
            upiReferenceNumber = parsed.upiReferenceNumber ?: ref,
            rawContent = parsed.rawBody,
            timestamp = parsed.timestamp,
            status = PendingStatus.PENDING,
            source = TransactionSource.EMAIL
        )

        val outcome = coordinator.ingestDetectedTransaction(
            pending = entity,
            externalMessageId = "$account:${message.id}",
            upiSettlementManager = app.appContainer.upiSettlementManager,
            upiPaymentReconciler = app.appContainer.upiPaymentReconciler,
            allowAutomaticReconciliation = GmailEvidenceVerifier.hasAlignedAuthentication(headers, from)
        )
        GmailSyncScheduler.recordEmailTransactionDetected(applicationContext, parsed.timestamp)

        if (outcome is IngestionOutcome.InsertedPending && outcome.status == PendingStatus.PENDING) {
            TransactionNotificationHelper.showPendingTransactionNotification(
                context = applicationContext,
                pendingId = outcome.pendingId,
                amountPaise = parsed.amountPaise,
                merchantOrBank = parsed.merchant ?: parsed.suggestedTitle ?: parsed.bankName,
                phoneNumber = parsed.phoneNumber,
                upiId = parsed.upiId,
                source = TransactionSource.EMAIL
            )
        }
    }
}
