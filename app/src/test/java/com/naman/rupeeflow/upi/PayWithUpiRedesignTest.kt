package com.naman.rupeeflow.upi

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.email.HdfcEmailParser
import com.naman.rupeeflow.data.email.IngestionOutcome
import com.naman.rupeeflow.data.email.TransactionIngestionCoordinator
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.PendingStatus
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.local.entity.PendingTransactionEntity
import com.naman.rupeeflow.data.local.entity.TagEntity
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.CategoryRepositoryImpl
import com.naman.rupeeflow.data.repository.PendingTransactionRepository
import com.naman.rupeeflow.data.repository.PendingTransactionRepositoryImpl
import com.naman.rupeeflow.data.repository.TagRepository
import com.naman.rupeeflow.data.repository.TagRepositoryImpl
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.data.repository.TransactionRepositoryImpl
import com.naman.rupeeflow.domain.model.TransactionSource
import com.naman.rupeeflow.domain.model.TransactionStatus
import com.naman.rupeeflow.domain.model.TransactionType
import com.naman.rupeeflow.ui.screens.upi.UpiPaymentFlowStep
import com.naman.rupeeflow.ui.screens.upi.UpiPaymentViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
class PayWithUpiRedesignTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var transactionRepository: TransactionRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var tagRepository: TagRepository
    private lateinit var pendingTransactionRepository: PendingTransactionRepository
    private lateinit var reconciler: UpiPaymentReconciler
    private lateinit var coordinator: TransactionIngestionCoordinator

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val testNow: Long = ZonedDateTime.of(2026, 12, 11, 14, 15, 0, 0, istZone).toInstant().toEpochMilli()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()

        transactionRepository = TransactionRepositoryImpl(
            transactionDao = database.transactionDao(),
            categoryDao = database.categoryDao(),
            friendDao = database.friendDao(),
            tagDao = database.tagDao()
        )
        categoryRepository = CategoryRepositoryImpl(database.categoryDao())
        tagRepository = TagRepositoryImpl(database.tagDao(), database.transactionDao(), database)
        pendingTransactionRepository = PendingTransactionRepositoryImpl(database.pendingTransactionDao())
        reconciler = UpiPaymentReconciler(transactionRepository, pendingTransactionRepository)
        coordinator = TransactionIngestionCoordinator(database)

        runBlocking {
            database.categoryDao().insertCategory(
                CategoryEntity(id = 1L, name = "Food", iconName = "restaurant", colorHex = "#F97316", isDefault = true)
            )
            database.categoryDao().insertCategory(
                CategoryEntity(id = 2L, name = "Groceries", iconName = "shopping_cart", colorHex = "#10B981", isDefault = false)
            )
            database.categoryDao().insertCategory(
                CategoryEntity(id = 3L, name = "Shopping", iconName = "shopping_bag", colorHex = "#6366F1", isDefault = false)
            )
            database.tagDao().insertTag(TagEntity(id = 10L, name = "Hostel", normalizedName = "hostel", colorHex = "#3B82F6"))
            database.tagDao().insertTag(TagEntity(id = 11L, name = "Essentials", normalizedName = "essentials", colorHex = "#10B981"))
            database.tagDao().insertTag(TagEntity(id = 12L, name = "Personal", normalizedName = "personal", colorHex = "#8B5CF6"))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun scanStaticAndDynamicAndOpenQrs_andRejectInvalidQrsGracefully() = runBlocking {
        val vm = UpiPaymentViewModel(transactionRepository, categoryRepository, reconciler, tagRepository)
        vm.uiState.first { !it.isLoading && it.categories.size == 3 && it.availableTags.size == 3 }

        // 1. Static merchant QR (no amount)
        val staticOk = vm.applyScannedQrPayload("upi://pay?pa=annapurna@okicici&pn=Annapurna%20Store&mc=5411&cu=INR")
        assertTrue(staticOk)
        var state = vm.uiState.value
        assertEquals(UpiPaymentFlowStep.PAYMENT_DETAILS, state.flowStep)
        assertEquals("annapurna@okicici", state.recipientUpiId)
        assertEquals("Annapurna Store", state.recipientName)
        assertTrue(state.hasExplicitMerchantName)
        assertEquals("", state.amountInput)
        assertNull(state.originalQrAmountDisplay)
        assertFalse(state.isDynamicQr)
        assertEquals("Groceries", state.selectedCategory?.name)

        // 2. Dynamic merchant QR with predefined amount & ref
        val dynamicOk = vm.applyScannedQrPayload("upi://pay?pa=bistro@ybl&pn=Bistro%20Cafe&am=450.50&tr=ORD771&tn=Cold%20Coffee&mc=5814&cu=INR")
        assertTrue(dynamicOk)
        state = vm.uiState.value
        assertTrue(state.isDynamicQr)
        assertEquals("450.50", state.amountInput)
        assertEquals("₹450.50", state.originalQrAmountDisplay)
        assertEquals("ORD771", state.scannedTransactionRef)
        assertEquals("Cold Coffee", state.description)
        assertEquals("Food", state.selectedCategory?.name)

        // 3. QR without explicit merchant name (`pn` missing) must NEVER invent name from VPA
        val noNameOk = vm.applyScannedQrPayload("upi://pay?pa=vendor99@sbi&cu=INR")
        assertTrue(noNameOk)
        state = vm.uiState.value
        assertEquals("", state.recipientName)
        assertFalse(state.hasExplicitMerchantName)

        // 4. Invalid / non-UPI QRs rejected gracefully with helpful formError
        assertFalse(vm.applyScannedQrPayload("https://merchant.example.com/checkout"))
        assertNotNull(vm.uiState.value.formError)
        assertFalse(vm.applyScannedQrPayload(""))
        assertNotNull(vm.uiState.value.formError)
        assertFalse(vm.applyScannedQrPayload("upi://pay?pa=bad-vpa&cu=INR"))
        assertNotNull(vm.uiState.value.formError)
        assertFalse(vm.applyScannedQrPayload("upi://pay?pa=shop@okaxis&cu=USD&am=10"))
        assertNotNull(vm.uiState.value.formError)
    }

    @Test
    fun editScannedAmountAddCategoryDateMultiTagsAccountAndReuseSingleOutgoingUri() = runBlocking {
        val vm = UpiPaymentViewModel(transactionRepository, categoryRepository, reconciler, tagRepository)
        vm.uiState.first { !it.isLoading && it.categories.size == 3 && it.availableTags.size == 3 }

        // Dynamic QR scanned with initial amount ₹200
        assertTrue(
            vm.applyScannedQrPayload("upi://pay?pa=citymart@hdfcbank&pn=City%20Mart&am=200.00&mc=5411&cu=INR")
        )
        // Edit amount, set custom date, category, multiple tags, account source & description
        val customDate = ZonedDateTime.of(2026, 12, 10, 19, 30, 0, 0, istZone).toInstant().toEpochMilli()
        vm.onAmountChanged("549.75")
        vm.onDateSelected(customDate)
        val shoppingCategory = vm.uiState.value.categories.first { it.name == "Shopping" }
        vm.onCategorySelected(shoppingCategory)
        vm.onToggleTag(10L) // Hostel
        vm.onToggleTag(11L) // Essentials
        vm.onAccountSourceChanged("HDFC 4321")
        vm.onTitleChanged("Monthly Hostel Supplies")
        vm.onDescriptionChanged("Soap & Kitchen items")

        // Verify original QR amount badge stayed distinct from edited amount
        assertEquals("₹200", vm.uiState.value.originalQrAmountDisplay)

        val expectedUri = vm.buildCurrentOutgoingPaymentUri()
        assertNotNull(expectedUri)
        val parsedOutgoing = Uri.parse(expectedUri!!)
        assertEquals("citymart@hdfcbank", parsedOutgoing.getQueryParameter("pa"))
        assertEquals("City Mart", parsedOutgoing.getQueryParameter("pn"))
        assertEquals("549.75", parsedOutgoing.getQueryParameter("am"))
        assertEquals("INR", parsedOutgoing.getQueryParameter("cu"))
        assertEquals("Soap & Kitchen items", parsedOutgoing.getQueryParameter("tn"))

        // Share intent & QR bitmap must contain exact same URI
        val shareIntent = UpiQrCodeGenerator.buildShareNativePaymentLinkIntent(
            upiUri = expectedUri,
            receiverName = "City Mart",
            receiverUpiId = "citymart@hdfcbank",
            amountPaise = 54975L,
            note = "Soap & Kitchen items"
        )
        assertTrue(shareIntent.action == Intent.ACTION_CHOOSER)
        val bitmap = UpiQrCodeGenerator.generateQrBitmap(expectedUri, sizePixels = 360)
        assertEquals(expectedUri, UpiQrCodeParser.decodeQrFromBitmap(bitmap))

        // Initiate payment -> persists metadata & returns to ENTRY while staying PENDING
        val ready = CompletableDeferred<UpiInitiationResult>()
        vm.validateAndInitiatePayment { ready.complete(it) }
        val result = withTimeout(5000L) { ready.await() }

        assertEquals(expectedUri, result.paymentUri)
        assertEquals(UpiPaymentFlowStep.ENTRY, vm.uiState.value.flowStep)

        val savedPending = transactionRepository.getTransactionById(result.transactionId)!!
        assertEquals(TransactionStatus.PENDING, savedPending.transactionStatus)
        assertEquals(54975L, savedPending.amountPaise)
        assertEquals(shoppingCategory.id, savedPending.categoryId)
        assertEquals(customDate, savedPending.transactionDate)
        assertEquals("HDFC 4321", savedPending.accountSource)
        assertEquals(10L, savedPending.tagId)
        assertEquals(listOf(10L, 11L), savedPending.tagIds)
        assertEquals(2, savedPending.tags.size)
        assertFalse(savedPending.bankConfirmationArrived)
    }

    @Test
    fun manualEntryAndUpiAppDiscovery_handlesZeroOneAndMultipleInstalledApps() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val shadowPm = Shadows.shadowOf(context.packageManager)

        // Initially 0 UPI apps registered in ShadowPackageManager
        assertFalse(UpiIntentBuilder.isAnyUpiAppInstalled(context))

        // Register single app (BHIM)
        val bhimInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = UpiIntentBuilder.BHIM_PACKAGE
                name = "in.org.npci.upiapp.HomeActivity"
            }
        }
        val queryIntent = Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay?pa=payee@upi&pn=Payee&am=1.00&cu=INR"))
        shadowPm.addResolveInfoForIntent(queryIntent, bhimInfo)
        val singleList = UpiIntentBuilder.getInstalledUpiApps(context)
        assertTrue(singleList.any { it.packageName == UpiIntentBuilder.BHIM_PACKAGE })

        // Add GPay, PhonePe & Paytm
        listOf(
            UpiIntentBuilder.GOOGLE_PAY_PACKAGE to "GPayActivity",
            UpiIntentBuilder.PHONEPE_PACKAGE to "PhonePeActivity",
            UpiIntentBuilder.PAYTM_PACKAGE to "PaytmActivity"
        ).forEach { (pkg, cls) ->
            shadowPm.addResolveInfoForIntent(
                queryIntent,
                ResolveInfo().apply {
                    activityInfo = ActivityInfo().apply {
                        packageName = pkg
                        name = "$pkg.$cls"
                    }
                }
            )
        }
        val multiList = UpiIntentBuilder.getInstalledUpiApps(context)
        assertTrue(multiList.size >= 4)

        // Manual entry flow in ViewModel
        val vm = UpiPaymentViewModel(transactionRepository, categoryRepository, reconciler, tagRepository)
        vm.uiState.first { !it.isLoading }
        vm.startManualEntry()
        assertEquals(UpiPaymentFlowStep.PAYMENT_DETAILS, vm.uiState.value.flowStep)
        assertFalse(vm.uiState.value.isScannedFromQr)

        vm.onRecipientUpiChanged("rajesh.sharma@okhdfcbank")
        vm.onRecipientNameChanged("Rajesh Sharma")
        vm.onAmountChanged("150.00")
        vm.onTargetAppSelected(UpiIntentBuilder.GOOGLE_PAY_PACKAGE)

        val ready = CompletableDeferred<UpiInitiationResult>()
        vm.validateAndInitiatePayment { ready.complete(it) }
        val result = withTimeout(5000L) { ready.await() }
        assertEquals(UpiIntentBuilder.GOOGLE_PAY_PACKAGE, result.baseIntent.`package`)

        // Verify handling when no UPI app is available on launch
        val unavailableTxn = reconciler.initiatePayment("shop@okaxis", "Local Shop", 9900L, "Snack", transactionDate = testNow)
        vm.handleUpiAppUnavailable(unavailableTxn.transactionId)
        val markedFailed = vm.uiState.first { it.formError != null }.let {
            transactionRepository.getTransactionById(unavailableTxn.transactionId)!!
        }
        assertEquals(TransactionStatus.FAILED, markedFailed.transactionStatus)
    }

    @Test
    fun handlesCancellationFailureUnknownSuccessSmsAndEmailReconciliationWithoutDuplicates() = runBlocking {
        val vm = UpiPaymentViewModel(transactionRepository, categoryRepository, reconciler, tagRepository)
        vm.uiState.first { !it.isLoading }

        // A. Cancellation outcome
        val cancelInit = reconciler.initiatePayment("cab@okicici", "City Cab", 18000L, "Cab Ride", transactionDate = testNow)
        val cancelled = reconciler.handleUpiActivityResult(
            cancelInit.transactionId,
            Activity.RESULT_CANCELED,
            null
        )
        assertEquals(TransactionStatus.CANCELLED, cancelled.transactionStatus)

        // B. Failed outcome
        val failInit = reconciler.initiatePayment("food@okaxis", "Food Plaza", 25000L, "Lunch", transactionDate = testNow)
        val failed = reconciler.handleUpiActivityResult(
            failInit.transactionId,
            Activity.RESULT_OK,
            Intent().putExtra("response", "Status=FAILURE&responseCode=ZA")
        )
        assertEquals(TransactionStatus.FAILED, failed.transactionStatus)

        // C. Unknown / Status=SUCCESS from app + full SMS reconciliation + email deduplication preserving tags
        val init = reconciler.initiatePayment(
            recipientUpiId = "swiggy@icici",
            recipientName = "Swiggy",
            amountPaise = 42000L,
            title = "Team Dinner",
            description = "Dinner order",
            categoryId = 1L,
            transactionDate = testNow,
            tagIds = listOf(10L, 12L),
            accountSource = "HDFC 8899"
        )

        // App claims SUCCESS -> stays PENDING awaiting authoritative bank alert
        val afterReturn = reconciler.handleUpiActivityResult(
            init.transactionId,
            Activity.RESULT_OK,
            Intent().putExtra("response", "Status=SUCCESS&txnId=TXN001&ApprovalRefNo=612345678901")
        )
        assertEquals(TransactionStatus.PENDING, afterReturn.transactionStatus)
        assertFalse(afterReturn.bankConfirmationArrived)

        // Bank SMS arrives -> reconciles in-place preserving multi-tags, category, account, date
        val smsOutcome = coordinator.ingestDetectedTransaction(
            pending = PendingTransactionEntity(
                detectedAmountPaise = 42000L,
                detectedType = TransactionType.EXPENSE,
                detectedBank = "HDFC Bank",
                detectedMerchant = "Swiggy",
                referenceNumber = "612345678901",
                upiReferenceNumber = "612345678901",
                detectedAccount = "8899",
                rawContent = "Amt Sent Rs.420.00 From HDFC Bank A/C *8899 To Swiggy Ref 612345678901",
                timestamp = testNow + 10_000L,
                source = TransactionSource.SMS
            ),
            upiPaymentReconciler = reconciler
        )
        assertTrue(smsOutcome is IngestionOutcome.ReconciledUpiPayment)

        // Delayed Gmail alert for the SAME UTR arrives -> parsed by HdfcEmailParser & deduplicated!
        val parsedEmail = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "HDFC Bank: You have done a UPI txn of Rs 420.00",
            body = "Dear Customer,\nRs.420.00 has been debited from account **8899 to VPA swiggy@icici Swiggy on 11-12-26. Your UPI transaction reference number is 612345678901.",
            timestamp = testNow + 30_000L
        )
        assertNotNull(parsedEmail)
        val emailOutcome = coordinator.ingestDetectedTransaction(
            pending = toEmailPendingEntity(parsedEmail!!),
            externalMessageId = "gmail-swiggy-001",
            upiPaymentReconciler = reconciler
        )
        assertTrue(
            emailOutcome is IngestionOutcome.DuplicateSkipped ||
                emailOutcome is IngestionOutcome.EnrichedExistingPending
        )
        assertTrue(pendingTransactionRepository.getPendingTransactionsList().isEmpty())

        // Verify single transaction row with full metadata intact
        val activeTxns = transactionRepository.getAllTransactionsList().filter { it.transactionStatus == TransactionStatus.ACTIVE }
        assertEquals(1, activeTxns.size)
        val verified = activeTxns.single()
        assertEquals(init.transactionId, verified.id)
        assertEquals(42000L, verified.amountPaise)
        assertEquals("612345678901", verified.upiReferenceNumber)
        assertEquals("HDFC 8899", verified.accountSource)
        assertEquals(listOf(10L, 12L), verified.tagIds)
        assertEquals(2, verified.tags.size)
        assertTrue(verified.bankConfirmationArrived)
    }

    @Test
    fun emailDetectionAloneReconcilesInitiatedUpiPaymentWithMultiTags() = runBlocking {
        val init = reconciler.initiatePayment(
            recipientUpiId = "zomato@hdfcbank",
            recipientName = "Zomato",
            amountPaise = 31500L,
            title = "Biryani Order",
            categoryId = 1L,
            transactionDate = testNow,
            tagIds = listOf(11L)
        )

        val parsedEmail = HdfcEmailParser.parse(
            fromHeader = "alerts@hdfcbank.net",
            subject = "HDFC Bank UPI transaction alert",
            body = "Rs.315.00 debited from a/c **1122 to VPA zomato@hdfcbank Zomato. UPI Reference Number: 778899001122.",
            timestamp = testNow + 20_000L
        )
        assertNotNull(parsedEmail)

        val emailOutcome = coordinator.ingestDetectedTransaction(
            pending = toEmailPendingEntity(parsedEmail!!),
            externalMessageId = "gmail-zomato-002",
            upiPaymentReconciler = reconciler
        )
        assertTrue(emailOutcome is IngestionOutcome.ReconciledUpiPayment)

        val all = transactionRepository.getAllTransactionsList()
        assertEquals(1, all.size)
        val saved = all.single()
        assertEquals(init.transactionId, saved.id)
        assertEquals(TransactionStatus.ACTIVE, saved.transactionStatus)
        assertEquals(TransactionSource.EMAIL.name, saved.reconciliationSource)
        assertEquals("778899001122", saved.upiReferenceNumber)
        assertEquals(listOf(11L), saved.tagIds)
    }

    private fun toEmailPendingEntity(parsed: com.naman.rupeeflow.data.sms.ParsedSmsResult): PendingTransactionEntity {
        val ref = parsed.upiReferenceNumber ?: parsed.referenceNumber
        return PendingTransactionEntity(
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
    }
}
