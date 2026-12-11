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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HdfcGmailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = GmailSyncScheduler.getConnectedAccount(applicationContext)
            ?: return@withContext Result.success()
        try {
            val credential = GoogleAccountCredential.usingOAuth2(
                applicationContext, listOf(GmailScopes.GMAIL_READONLY)
            ).apply { selectedAccountName = account }
            val gmail = Gmail.Builder(
                GoogleNetHttpTransport.newTrustedTransport(), GsonFactory.getDefaultInstance(), credential
            ).setApplicationName("RupeeFlow").build()

            val app = applicationContext as? RupeeFlowApplication ?: return@withContext Result.failure()
            val coordinator = TransactionIngestionCoordinator(app.appContainer.database)

            val lastSyncMs = GmailSyncScheduler.getLastSyncTimestamp(applicationContext)
            val query = BankEmailSupportCatalog.buildGmailSyncQuery(
                sinceEpochSeconds = lastSyncMs.takeIf { it > 0L }?.div(1000L)
            )

            // Process up to 500 recent messages across supported bank domains safely & idempotently.
            var pageToken: String? = null
            var processed = 0
            do {
                val page = gmail.users().messages().list("me")
                    .setQ(query)
                    .setMaxResults(100L)
                    .setPageToken(pageToken)
                    .execute()
                for (ref in page.messages.orEmpty()) {
                    val message = gmail.users().messages().get("me", ref.id).setFormat("full").execute()
                    processMessage(message, coordinator, app)
                    processed++
                    if (processed >= 500) break
                }
                pageToken = if (processed >= 500) null else page.nextPageToken
            } while (!pageToken.isNullOrBlank())

            GmailSyncScheduler.recordSyncCompleted(applicationContext)
            Result.success()
        } catch (authErr: UserRecoverableAuthIOException) {
            GmailSyncScheduler.recordSyncError(
                applicationContext,
                "Gmail authorization expired or revoked. Please reconnect your Gmail account.",
                authExpired = true
            )
            Result.failure()
        } catch (apiErr: GoogleJsonResponseException) {
            val statusCode = apiErr.statusCode
            val authFailed = statusCode == 401 || statusCode == 403
            GmailSyncScheduler.recordSyncError(
                applicationContext,
                if (authFailed) "Gmail authorization rejected ($statusCode). Please reconnect." else "Gmail API error ($statusCode). Will retry.",
                authExpired = authFailed
            )
            if (authFailed) Result.failure() else Result.retry()
        } catch (e: Exception) {
            GmailSyncScheduler.recordSyncError(
                applicationContext,
                e.message?.takeIf { it.isNotBlank() } ?: "Temporary network failure during Gmail sync.",
                authExpired = false
            )
            Result.retry()
        }
    }

    private suspend fun processMessage(
        message: Message,
        coordinator: TransactionIngestionCoordinator,
        app: RupeeFlowApplication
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
            externalMessageId = message.id,
            upiSettlementManager = app.appContainer.upiSettlementManager,
            upiPaymentReconciler = app.appContainer.upiPaymentReconciler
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
