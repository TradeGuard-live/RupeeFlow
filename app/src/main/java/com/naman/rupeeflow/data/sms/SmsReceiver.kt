package com.naman.rupeeflow.data.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.data.email.IngestionOutcome
import com.naman.rupeeflow.data.email.TransactionIngestionCoordinator
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()
        if (messages.isNullOrEmpty() || messages.size > 32) return

        val app = context.applicationContext as? RupeeFlowApplication ?: return
        val userPrefsRepo = app.appContainer.userPreferencesRepository

        // Reconstruct multi-part SMS if needed
        val fullBodyBuilder = java.lang.StringBuilder()
        var sender: String? = null
        var timestamp = System.currentTimeMillis()

        for (sms in messages) {
            sender = sms.displayOriginatingAddress ?: sms.originatingAddress
            timestamp = sms.timestampMillis
            fullBodyBuilder.append(sms.displayMessageBody ?: sms.messageBody ?: "")
            if (fullBodyBuilder.length > SmsParser.MAX_MESSAGE_CHARS) return
        }

        val fullBody = fullBodyBuilder.toString()
        if (fullBody.isBlank()) return

        // Use goAsync() to guarantee execution completion before BroadcastReceiver termination
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = userPrefsRepo.userPreferencesFlow.first()
                if (!prefs.smsDetectionEnabled) return@launch

                // Parse message
                val parseResult = SmsParser.parse(fullBody, sender, timestamp)
                val isUnknownCandidate = parseResult.isUnknown &&
                        !parseResult.isOtp &&
                        !parseResult.isPromotional &&
                        !parseResult.isBalanceInquiry &&
                        !parseResult.isFailed

                if (!parseResult.isValidTransaction && !isUnknownCandidate) return@launch

                // Location capture on detection (if opted in or permission granted)
                val capturedLocation = when {
                    prefs.locationCaptureMode == com.naman.rupeeflow.domain.model.LocationCaptureMode.OFF -> {
                        com.naman.rupeeflow.location.LocationDiagnostics.logCaptureSkippedOff()
                        null
                    }
                    prefs.locationCaptureMode == com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_DETECTION -> {
                        com.naman.rupeeflow.location.LocationDiagnostics.logCaptureRequested("SMS received")
                        com.naman.rupeeflow.location.OfflineLocationManager.captureDetectionLocation(context, timeoutMs = 2500L)
                    }
                    else -> null
                }

                val pendingStatus = if (parseResult.isValidTransaction) PendingStatus.PENDING else PendingStatus.UNKNOWN

                val entity = PendingTransactionEntity(
                    detectedAmountPaise = parseResult.amountPaise,
                    detectedType = parseResult.type,
                    detectedBank = parseResult.bankName,
                    detectedAccount = parseResult.accountLast4,
                    detectedMerchant = parseResult.merchant,
                    rawMerchant = parseResult.merchant,
                    merchantNormalized = MerchantNormalizer.normalize(parseResult.merchant).takeIf { it.isNotBlank() },
                    detectedTitle = parseResult.suggestedTitle ?: parseResult.merchant,
                    sourcePackage = null,
                    phoneNumber = parseResult.phoneNumber,
                    upiId = parseResult.upiId,
                    referenceNumber = parseResult.referenceNumber ?: parseResult.upiReferenceNumber,
                    upiReferenceNumber = parseResult.upiReferenceNumber ?: parseResult.referenceNumber,
                    rawContent = parseResult.rawBody,
                    timestamp = parseResult.timestamp,
                    status = pendingStatus,
                    source = TransactionSource.SMS,
                    latitude = capturedLocation?.latitude,
                    longitude = capturedLocation?.longitude,
                    accuracyMeters = capturedLocation?.accuracyMeters,
                    locationCapturedAt = capturedLocation?.locationCapturedAt,
                    locationSource = if (capturedLocation != null) com.naman.rupeeflow.domain.model.LocationSource.DEVICE_AT_DETECTION else null,
                    locationLabel = null,
                    googleMapsUrl = capturedLocation?.googleMapsUrl
                )

                val coordinator = TransactionIngestionCoordinator(app.appContainer.database)
                val outcome = coordinator.ingestDetectedTransaction(
                    pending = entity,
                    upiSettlementManager = app.appContainer.upiSettlementManager,
                    upiPaymentReconciler = app.appContainer.upiPaymentReconciler
                )
                com.naman.rupeeflow.data.email.GmailSyncScheduler.recordSmsTransactionDetected(context, parseResult.timestamp)

                if (outcome is IngestionOutcome.InsertedPending) {
                    com.naman.rupeeflow.location.LocationDiagnostics.logDatabaseSave(true, outcome.pendingId)
                    if (capturedLocation != null) {
                        com.naman.rupeeflow.location.LocationDiagnostics.logAssociationSucceeded(outcome.pendingId)
                    }
                    if (outcome.status == PendingStatus.PENDING) {
                        TransactionNotificationHelper.showPendingTransactionNotification(
                            context = context,
                            pendingId = outcome.pendingId,
                            amountPaise = parseResult.amountPaise,
                            merchantOrBank = parseResult.merchant ?: parseResult.bankName,
                            phoneNumber = parseResult.phoneNumber,
                            upiId = parseResult.upiId,
                            source = TransactionSource.SMS
                        )
                    }
                }
            } catch (_: Exception) {
                // Safeguard against unhandled exceptions during background processing
            } finally {
                pendingResult.finish()
            }
        }
    }
}
