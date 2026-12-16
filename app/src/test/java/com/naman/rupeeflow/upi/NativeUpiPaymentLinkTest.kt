package com.naman.rupeeflow.upi

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepositoryImpl
import com.naman.rupeeflow.domain.model.Friend
import com.naman.rupeeflow.domain.model.SettlementPaymentStatus
import com.naman.rupeeflow.domain.model.SettlementVerificationStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class NativeUpiPaymentLinkTest {

    private lateinit var context: Context
    private lateinit var database: RupeeFlowDatabase
    private lateinit var friendRepository: FriendRepositoryImpl
    private lateinit var settlementRepository: SettlementRepositoryImpl
    private lateinit var settlementManager: UpiSettlementManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, RupeeFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        friendRepository = FriendRepositoryImpl(database.friendDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao(), context)
        settlementManager = UpiSettlementManager(settlementRepository, null, friendRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun registerFakeUpiApp(packageName: String) {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val component = ComponentName(packageName, "$packageName.UpiActivity")
        shadowPm.addActivityIfNotPresent(component)
        shadowPm.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("upi")
                addDataAuthority("pay", null)
            }
        )
    }

    // Scenario 1: Generate a UPI link for ₹500
    @Test
    fun generatesNativeUpiLinkFor500Rupees() {
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "rahul.sharma@okhdfcbank",
            receiverName = "Rahul Sharma",
            amountPaise = 50000L,
            note = "Dinner Settlement"
        )
        assertTrue(uriStr.startsWith("upi://pay?"))
        assertTrue(uriStr.contains("pa=rahul.sharma@okhdfcbank"))
        assertTrue(uriStr.contains("am=500.00"))
        assertTrue(uriStr.contains("cu=INR"))

        val parsed = Uri.parse(uriStr)
        assertEquals("upi", parsed.scheme)
        assertEquals("pay", parsed.host)
        assertEquals("rahul.sharma@okhdfcbank", parsed.getQueryParameter("pa"))
        assertEquals("Rahul Sharma", parsed.getQueryParameter("pn"))
        assertEquals("500.00", parsed.getQueryParameter("am"))
        assertEquals("INR", parsed.getQueryParameter("cu"))
        assertEquals("Dinner Settlement", parsed.getQueryParameter("tn"))
        assertNull("Native payment link should not rely on external web domain", parsed.host?.takeIf { it.contains('.') })
    }

    // Scenario 2: Generate a link with spaces and special characters in note & prevent URI injection
    @Test
    fun encodesSpacesAndSpecialCharactersInTransactionNoteSafely() {
        val note = "Hostel Mess & Chai + Tip #1 (Dec) &am=1.00"
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "mess@icici",
            receiverName = "Aarav & Sons",
            amountPaise = 25075L,
            note = note
        )
        val parsed = Uri.parse(uriStr)
        assertEquals("mess@icici", parsed.getQueryParameter("pa"))
        assertEquals("Aarav & Sons", parsed.getQueryParameter("pn"))
        assertEquals("250.75", parsed.getQueryParameter("am"))
        assertEquals(note, parsed.getQueryParameter("tn"))
        assertEquals(1, uriStr.split("am=").size - 1)
    }

    // Scenario 2b: Open-amount request intentionally omits 'am'
    @Test
    fun openAmountRequestOmitsAmountParameter() {
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "priya@ybl",
            receiverName = "Priya Verma",
            amountPaise = null,
            note = "Gift contribution"
        )
        val parsed = Uri.parse(uriStr)
        assertEquals("priya@ybl", parsed.getQueryParameter("pa"))
        assertEquals("Priya Verma", parsed.getQueryParameter("pn"))
        assertNull("Open-amount link must omit 'am'", parsed.getQueryParameter("am"))
        assertEquals("INR", parsed.getQueryParameter("cu"))
        assertEquals("Gift contribution", parsed.getQueryParameter("tn"))
    }

    // Scenario 3: Copy generated link to clipboard
    @Test
    fun copiesCompleteNativeLinkToClipboard() {
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "kabir@okaxis",
            receiverName = "Kabir",
            amountPaise = 50000L,
            note = "Cab Share"
        )
        val copied = UpiQrCodeGenerator.copyUpiLinkToClipboard(context, uriStr)
        assertTrue(copied)

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals(uriStr, clipText)
    }

    // Scenario 4: Share link through Android's ACTION_SEND sharing sheet
    @Test
    fun buildsActionSendShareSheetContainingExactNativeLink() {
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "kabir@okaxis",
            receiverName = "Kabir",
            amountPaise = 50000L,
            note = "Movie Ticket"
        )
        val chooser = UpiQrCodeGenerator.buildShareNativePaymentLinkIntent(
            upiUri = uriStr,
            receiverName = "Kabir",
            receiverUpiId = "kabir@okaxis",
            amountPaise = 50000L,
            note = "Movie Ticket"
        )
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(target)
        assertEquals(Intent.ACTION_SEND, target!!.action)
        assertEquals("text/plain", target.type)
        val text = target.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(text.contains(uriStr))
    }

    // Scenarios 5 & 6: Open link with single or multiple installed UPI apps
    @Test
    fun opensLinkViaActionViewWhenSingleOrMultipleUpiAppsInstalled() {
        registerFakeUpiApp(UpiIntentBuilder.GOOGLE_PAY_PACKAGE)
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "store@okhdfcbank",
            receiverName = "Fresh Store",
            amountPaise = 15000L,
            note = "Groceries"
        )
        val singleChooser = UpiQrCodeGenerator.buildPayUsingUpiIntent(context, uriStr)
        assertNotNull(singleChooser)
        assertEquals(Intent.ACTION_CHOOSER, singleChooser!!.action)
        val singleInner = singleChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_VIEW, singleInner.action)
        assertEquals(uriStr, singleInner.dataString)

        // Register a second UPI app and ensure both resolve without forcing a single app
        registerFakeUpiApp(UpiIntentBuilder.PHONEPE_PACKAGE)
        val handlers = UpiQrCodeGenerator.resolveUpiHandlers(context, uriStr)
        assertEquals(2, handlers.size)
        val multiChooser = UpiQrCodeGenerator.buildPayUsingUpiIntent(context, uriStr)
        assertNotNull(multiChooser)
        assertEquals(Intent.ACTION_CHOOSER, multiChooser!!.action)
    }

    // Scenario 7: Handle no compatible UPI app installed gracefully
    @Test
    fun returnsNullSafelyWhenNoUpiAppIsInstalled() {
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "store@okhdfcbank",
            receiverName = "Fresh Store",
            amountPaise = 15000L,
            note = "Groceries"
        )
        assertTrue(UpiQrCodeGenerator.resolveUpiHandlers(context, uriStr).isEmpty())
        assertNull(UpiQrCodeGenerator.buildPayUsingUpiIntent(context, uriStr))
    }

    // Scenario 8: QR bitmap encodes the EXACT same native UPI payment link URI
    @Test
    fun generatedQrBitmapDecodesToExactSameNativeUpiUri() {
        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri(
            receiverUpiId = "naman@okhdfcbank",
            receiverName = "Naman",
            amountPaise = 50000L,
            note = "Trip Split & Food"
        )
        val bitmap = UpiQrCodeGenerator.generateQrBitmap(uriStr, sizePixels = 512)
        val decoded = UpiQrCodeParser.decodeQrFromBitmap(bitmap)
        assertEquals(uriStr, decoded)
    }

    // Scenario 9: Reject invalid UPI IDs and invalid amounts
    @Test
    fun rejectsInvalidUpiIdsAndNonPositiveFixedAmounts() {
        assertThrows(IllegalArgumentException::class.java) {
            UpiQrCodeGenerator.buildNativePaymentLinkUri("not-a-vpa", "User", 50000L, "Note")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpiQrCodeGenerator.buildNativePaymentLinkUri("user&am=1@upi", "User", 50000L, "Note")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpiQrCodeGenerator.buildNativePaymentLinkUri("valid@upi", "User", 0L, "Note")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpiQrCodeGenerator.buildNativePaymentLinkUri("valid@upi", "User", -500L, "Note")
        }
    }

    // Scenario 10: Opening / sharing native UPI link never auto-settles pending settlement
    @Test
    fun generatingSharingAndOpeningNativeLinkNeverMarksSettlementPaid() = runBlocking {
        registerFakeUpiApp(UpiIntentBuilder.BHIM_PACKAGE)
        val friendId = friendRepository.addFriend(Friend(name = "Rohan", upiId = "rohan@upi"))
        val friend = friendRepository.getFriendById(friendId)!!
        val settlementId = settlementManager.initiateQrSettlement(
            friend = friend,
            amountPaise = 50000L,
            isPayingFriend = false,
            qrReference = "RFQR_TEST_SAFE",
            note = "Rent share"
        )

        val uriStr = UpiQrCodeGenerator.buildNativePaymentLinkUri("me@okhdfcbank", "Me", 50000L, "Rent share")
        assertTrue(UpiQrCodeGenerator.copyUpiLinkToClipboard(context, uriStr))
        assertNotNull(UpiQrCodeGenerator.buildShareNativePaymentLinkIntent(uriStr, "Me", "me@okhdfcbank", 50000L, "Rent share"))
        assertNotNull(UpiQrCodeGenerator.buildPayUsingUpiIntent(context, uriStr))

        val stored = settlementRepository.getSettlementById(settlementId)!!
        assertEquals(SettlementPaymentStatus.INITIATED, stored.upiPaymentStatus)
        assertEquals(SettlementVerificationStatus.PENDING, stored.upiVerificationStatus)
    }
}
