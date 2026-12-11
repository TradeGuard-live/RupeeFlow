package com.naman.rupeeflow.upi

import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.CategoryEntity
import com.naman.rupeeflow.data.repository.CategoryRepository
import com.naman.rupeeflow.data.repository.CategoryRepositoryImpl
import com.naman.rupeeflow.data.repository.PendingTransactionRepository
import com.naman.rupeeflow.data.repository.PendingTransactionRepositoryImpl
import com.naman.rupeeflow.data.repository.TransactionRepository
import com.naman.rupeeflow.data.repository.TransactionRepositoryImpl
import com.naman.rupeeflow.ui.screens.upi.UpiPaymentViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

@RunWith(RobolectricTestRunner::class)
class UpiQrCodeScannerAndAutoFillTest {

    private lateinit var database: RupeeFlowDatabase
    private lateinit var transactionRepository: TransactionRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var pendingTransactionRepository: PendingTransactionRepository
    private lateinit var reconciler: UpiPaymentReconciler

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            RupeeFlowDatabase::class.java
        ).allowMainThreadQueries().build()

        transactionRepository = TransactionRepositoryImpl(
            database.transactionDao(),
            database.categoryDao(),
            database.friendDao()
        )
        categoryRepository = CategoryRepositoryImpl(database.categoryDao())
        pendingTransactionRepository = PendingTransactionRepositoryImpl(database.pendingTransactionDao())
        reconciler = UpiPaymentReconciler(transactionRepository, pendingTransactionRepository)

        runBlocking {
            database.categoryDao().insertCategory(
                CategoryEntity(id = 1L, name = "Food", iconName = "restaurant", colorHex = "#F97316", isDefault = true)
            )
            database.categoryDao().insertCategory(
                CategoryEntity(id = 2L, name = "Groceries", iconName = "shopping_cart", colorHex = "#10B981", isDefault = false)
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun parsesStaticShopQrWithoutAmountAndDynamicQrWithAmount() {
        val staticQr = "upi://pay?pa=RameshKirana@okicici&pn=Ramesh%20Kirana%20Store&mc=5411&cu=INR"
        val parsedStatic = UpiQrCodeParser.parseUriPayload(staticQr)
        assertNotNull(parsedStatic)
        assertEquals("rameshkirana@okicici", parsedStatic!!.recipientUpiId)
        assertEquals("Ramesh Kirana Store", parsedStatic.recipientName)
        assertNull(parsedStatic.amountPaise)
        assertNull(parsedStatic.formattedAmount)
        assertEquals("5411", parsedStatic.merchantCode)

        val dynamicQr = "upi://pay?pa=chai@ybl&pn=Chai+Point&am=149.50&tn=Masala%20Chai&tr=ORD991&mc=5814&cu=INR"
        val parsedDynamic = UpiQrCodeParser.parseUriPayload(dynamicQr)
        assertNotNull(parsedDynamic)
        assertEquals("chai@ybl", parsedDynamic!!.recipientUpiId)
        assertEquals("Chai Point", parsedDynamic.recipientName)
        assertEquals(14950L, parsedDynamic.amountPaise)
        assertEquals("149.50", parsedDynamic.formattedAmount)
        assertEquals("Masala Chai", parsedDynamic.transactionNote)
        assertEquals("5814", parsedDynamic.merchantCode)
        assertEquals("ORD991", parsedDynamic.transactionRef)
    }

    @Test
    fun rejectsInvalidOrNonUpiQrPayloads() {
        assertNull(UpiQrCodeParser.parseUriPayload("https://example.com/pay"))
        assertNull(UpiQrCodeParser.parseUriPayload("upi://mandate?pa=test@okicici"))
        assertNull(UpiQrCodeParser.parseUriPayload("upi://pay?pa=bad-vpa&pn=Test"))
        assertNull(UpiQrCodeParser.parseUriPayload("upi://pay?pa=ok@ybl&cu=USD&am=10"))
    }

    @Test
    fun decodesGeneratedQrBitmapRoundTrip() {
        val payload = "upi://pay?pa=store@okaxis&pn=Metro%20Mart&mc=5411&cu=INR"
        val bitmap = UpiQrCodeGenerator.generateQrBitmap(payload, sizePixels = 400)
        val decoded = UpiQrCodeParser.decodeQrFromBitmap(bitmap)
        assertEquals(payload, decoded)
    }

    @Test
    fun viewModelAutoFillsDetailsFromStaticQrAndPassesMerchantDetailsToUpiAppIntent() = runBlocking {
        val vm = UpiPaymentViewModel(transactionRepository, categoryRepository, reconciler)
        vm.uiState.first { !it.isLoading && it.categories.size == 2 }

        // User scans a static grocery store QR (no amount embedded)
        val applied = vm.applyScannedQrPayload(
            "upi://pay?pa=freshmart@okaxis&pn=Fresh%20Mart&mc=5411&cu=INR"
        )
        assertTrue(applied)

        val afterScan = vm.uiState.value
        assertTrue(afterScan.isScannedFromQr)
        assertEquals("freshmart@okaxis", afterScan.recipientUpiId)
        assertEquals("Fresh Mart", afterScan.recipientName)
        assertEquals("5411", afterScan.scannedMerchantCode)
        assertEquals("Groceries", afterScan.selectedCategory?.name)
        assertEquals("", afterScan.amountInput) // User enters amount themselves

        // User enters amount, title, description, and pays
        vm.onAmountChanged("325.00")
        vm.onTitleChanged("Weekly veggies")
        vm.onDescriptionChanged("Tomatoes and onions")

        val launchedDeferred = kotlinx.coroutines.CompletableDeferred<UpiInitiationResult>()
        vm.validateAndInitiatePayment { launchedDeferred.complete(it) }
        vm.uiState.first { it.activeTransactionId != null }
        val launchedResult = kotlinx.coroutines.withTimeout(5000L) { launchedDeferred.await() }

        val uri = Uri.parse(launchedResult.paymentUri)
        assertEquals("freshmart@okaxis", uri.getQueryParameter("pa"))
        assertEquals("Fresh Mart", uri.getQueryParameter("pn"))
        assertEquals("325.00", uri.getQueryParameter("am"))
        assertEquals("INR", uri.getQueryParameter("cu"))
        // Standard interoperable URI preserves percent-encoded `tn`; unsigned P2P omits `tr` & `mc`
        assertEquals("Tomatoes and onions", uri.getQueryParameter("tn"))
        assertNull(uri.getQueryParameter("mc"))
        assertNull(uri.getQueryParameter("tr"))

        // Title, description, category, and internalTransactionId remain stored locally in RupeeFlow
        val saved = transactionRepository.getTransactionById(launchedResult.transactionId)!!
        assertEquals("Weekly veggies", saved.title)
        assertEquals("Tomatoes and onions", saved.description)
        assertEquals(2L, saved.categoryId)
        assertEquals(launchedResult.internalTransactionId, saved.internalTransactionId)

        // Invalid scan clears cleanly with error
        val bad = vm.applyScannedQrPayload("not-a-upi-qr")
        assertFalse(bad)
        assertNotNull(vm.uiState.value.formError)
    }
}
