package com.naman.rupeeflow.data.sms

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.data.email.EmailParserRegistry
import com.naman.rupeeflow.data.email.GmailNotificationParseOutcome
import com.naman.rupeeflow.data.email.GmailSyncScheduler
import com.naman.rupeeflow.data.email.IngestionOutcome
import com.naman.rupeeflow.data.email.TransactionIngestionCoordinator
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.domain.model.TransactionSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections

class RupeeFlowNotificationListener : NotificationListenerService() {

    companion object {
        const val GMAIL_PACKAGE = "com.google.android.gm"
    }

    // Managed coroutine lifecycle
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.IO)

    // Thread-safe deduplication lock and recent cache
    private val processedKeys = Collections.synchronizedSet(LinkedHashSet<String>())
    private val mutex = Mutex()

    private val supportedPackages = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",                       // PhonePe
        "net.one97.paytm",                        // Paytm
        "in.org.npci.upiapp",                     // BHIM
        "com.dreamplug.androidapp",               // CRED
        "com.axis.mobile",                        // Axis
        "com.msf.kbank.mobile",                   // Kotak
        "com.csam.icici.bank.imobile",            // ICICI
        "com.snapwork.hdfc",                      // HDFC
        "com.sbi.lotusintouch",                   // SBI Yono
        "in.amazon.mShop.android.shopping"        // Amazon Pay
    )

    override fun onDestroy() {
        super.onDestroy()
        serviceJob.cancel()
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        super.onTaskRemoved(rootIntent)
        // System invokes onTaskRemoved when user swipes the app out of the Recents screen
        com.naman.rupeeflow.ui.screens.splash.SplashSessionManager.hasPlayedColdStartSplash = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        // Skip grouped summary notifications and ongoing background alerts
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val pkg = sbn.packageName ?: return
        val isGmailPackage = pkg == GMAIL_PACKAGE
        if (!isGmailPackage && pkg !in supportedPackages) return
        val extras = notification.extras ?: return

        val app = applicationContext as? RupeeFlowApplication ?: return
        val userPrefsRepo = app.appContainer.userPreferencesRepository

        val title = extras.getCharSequence("android.title")?.toString() ?: ""
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        val bigText = extras.getCharSequence("android.bigText")?.toString() ?: ""
        val subText = extras.getCharSequence("android.subText")?.toString() ?: ""
        val textLines = extras.getCharSequenceArray("android.textLines")
            ?.joinToString("\n") { it.toString() }
            ?: ""

        // Avoid repeating text when bigText contains text
        val primaryContent = when {
            bigText.isNotBlank() && bigText.contains(text) -> bigText
            text.isNotBlank() && text.contains(bigText) -> text
            else -> "$text $bigText".trim()
        }
        val content = listOf(primaryContent, subText, textLines)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n")
            .trim()
        val combined = "$title $content".trim()
        if (combined.isBlank() || combined.length > SmsParser.MAX_MESSAGE_CHARS) return

        // Fast in-memory deduplication check
        // Updates to a notification can contain new transaction evidence even with the same key/time.
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(combined.toByteArray()).joinToString("") { "%02x".format(it) }
        val dedupeKey = "${sbn.key}_${notification.`when`}_$digest"
        if (!processedKeys.add(dedupeKey)) return
        if (processedKeys.size > 200) {
            val iterator = processedKeys.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }

        serviceScope.launch {
            try {
                val prefs = userPrefsRepo.userPreferencesFlow.first()
                if (!prefs.notificationListenerEnabled) return@launch

                if (isGmailPackage) {
                    handleGmailNotification(
                        app = app,
                        prefs = prefs,
                        title = title,
                        body = content,
                        postTime = sbn.postTime,
                        pkg = pkg
                    )
                    return@launch
                }

                val parseResult = SmsParser.parseNotification(
                    title = title,
                    body = primaryContent.ifBlank { content },
                    packageName = pkg,
                    timestamp = sbn.postTime
                )
                val isUnknownCandidate = parseResult.isUnknown &&
                    !parseResult.isOtp &&
                    !parseResult.isPromotional &&
                    !parseResult.isBalanceInquiry &&
                    !parseResult.isFailed

                if (!parseResult.isValidTransaction && !isUnknownCandidate) return@launch

                ingestParsedResult(
                    app = app,
                    prefs = prefs,
                    parseResult = parseResult,
                    source = TransactionSource.NOTIFICATION,
                    sourcePackage = pkg
                )
            } catch (cancelled: CancellationException) {
                processedKeys.remove(dedupeKey)
                throw cancelled
            } catch (_: Exception) {
                processedKeys.remove(dedupeKey)
                // Safeguard against unhandled exceptions during background processing
            }
        }
    }

    private suspend fun handleGmailNotification(
        app: RupeeFlowApplication,
        prefs: com.naman.rupeeflow.data.repository.UserPreferences,
        title: String,
        body: String,
        postTime: Long,
        pkg: String
    ) {
        when (val outcome = EmailParserRegistry.parseGmailNotification(title, body, postTime)) {
            is GmailNotificationParseOutcome.NotBankEmail,
            is GmailNotificationParseOutcome.NonTransaction -> return
            is GmailNotificationParseOutcome.IncompleteNeedsSync -> {
                // Preview does not contain the complete email body — rely on Gmail API sync
                if (GmailSyncScheduler.isConnected(applicationContext)) {
                    GmailSyncScheduler.triggerImmediateSync(applicationContext)
                }
            }
            is GmailNotificationParseOutcome.ParsedComplete -> {
                val parsed = outcome.result
                ingestParsedResult(
                    app = app,
                    prefs = prefs,
                    parseResult = parsed,
                    source = TransactionSource.EMAIL,
                    sourcePackage = pkg
                )
                // If notification preview omitted UTR and Gmail sync is connected,
                // schedule immediate Gmail sync so full body UTR can enrich / reconcile cleanly.
                if (parsed.upiReferenceNumber.isNullOrBlank() &&
                    parsed.referenceNumber.isNullOrBlank() &&
                    GmailSyncScheduler.isConnected(applicationContext)
                ) {
                    GmailSyncScheduler.triggerImmediateSync(applicationContext)
                }
            }
        }
    }

    private suspend fun ingestParsedResult(
        app: RupeeFlowApplication,
        prefs: com.naman.rupeeflow.data.repository.UserPreferences,
        parseResult: ParsedSmsResult,
        source: TransactionSource,
        sourcePackage: String
    ) {
        mutex.withLock {
            val capturedLocation = when {
                prefs.locationCaptureMode == com.naman.rupeeflow.domain.model.LocationCaptureMode.OFF -> {
                    com.naman.rupeeflow.location.LocationDiagnostics.logCaptureSkippedOff()
                    null
                }
                prefs.locationCaptureMode == com.naman.rupeeflow.domain.model.LocationCaptureMode.ON_DETECTION -> {
                    com.naman.rupeeflow.location.LocationDiagnostics.logCaptureRequested("Notification received")
                    com.naman.rupeeflow.location.OfflineLocationManager.captureDetectionLocation(applicationContext, timeoutMs = 2500L)
                }
                else -> null
            }

            val pendingStatus = if (parseResult.isValidTransaction) PendingStatus.PENDING else PendingStatus.UNKNOWN

            val entity = PendingTransactionEntity(
                detectedAmountPaise = parseResult.amountPaise,
                detectedType = parseResult.type,
                detectedBank = parseResult.bankName ?: sourcePackage,
                detectedAccount = parseResult.accountLast4,
                detectedMerchant = parseResult.merchant,
                rawMerchant = parseResult.merchant,
                merchantNormalized = MerchantNormalizer.normalize(parseResult.merchant).takeIf { it.isNotBlank() },
                detectedTitle = parseResult.suggestedTitle ?: parseResult.merchant,
                sourcePackage = sourcePackage,
                phoneNumber = parseResult.phoneNumber,
                upiId = parseResult.upiId,
                referenceNumber = parseResult.referenceNumber ?: parseResult.upiReferenceNumber,
                upiReferenceNumber = parseResult.upiReferenceNumber ?: parseResult.referenceNumber,
                rawContent = parseResult.rawBody,
                timestamp = parseResult.timestamp,
                status = pendingStatus,
                source = source,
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
                upiSettlementManager = if (sourcePackage == GMAIL_PACKAGE) null else app.appContainer.upiSettlementManager,
                upiPaymentReconciler = if (sourcePackage == GMAIL_PACKAGE) null else app.appContainer.upiPaymentReconciler,
                allowAutomaticReconciliation = sourcePackage != GMAIL_PACKAGE
            )
            if (source == TransactionSource.EMAIL) {
                GmailSyncScheduler.recordEmailTransactionDetected(applicationContext, parseResult.timestamp)
            } else {
                GmailSyncScheduler.recordSmsTransactionDetected(applicationContext, parseResult.timestamp)
            }

            if (outcome is IngestionOutcome.InsertedPending) {
                com.naman.rupeeflow.location.LocationDiagnostics.logDatabaseSave(true, outcome.pendingId)
                if (capturedLocation != null) {
                    com.naman.rupeeflow.location.LocationDiagnostics.logAssociationSucceeded(outcome.pendingId)
                }
                if (outcome.status == PendingStatus.PENDING) {
                    TransactionNotificationHelper.showPendingTransactionNotification(
                        context = applicationContext,
                        pendingId = outcome.pendingId,
                        amountPaise = parseResult.amountPaise,
                        merchantOrBank = parseResult.merchant ?: parseResult.suggestedTitle ?: parseResult.bankName,
                        phoneNumber = parseResult.phoneNumber,
                        upiId = parseResult.upiId,
                        source = source
                    )
                }
            }
        }
    }
}
