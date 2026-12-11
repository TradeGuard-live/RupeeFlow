package com.naman.rupeeflow.upi

import android.content.Context
import android.content.Intent
import androidx.room.Room
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.repository.FriendRepository
import com.naman.rupeeflow.data.repository.FriendRepositoryImpl
import com.naman.rupeeflow.data.repository.SettlementRepository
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

@RunWith(RobolectricTestRunner::class)
class PhoneNumberPaymentTest {

    private lateinit var context: Context
    private lateinit var database: RupeeFlowDatabase
    private lateinit var friendRepository: FriendRepository
    private lateinit var settlementRepository: SettlementRepository
    private lateinit var upiSettlementManager: UpiSettlementManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, RupeeFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        friendRepository = FriendRepositoryImpl(database.friendDao())
        settlementRepository = SettlementRepositoryImpl(database.settlementDao(), database.friendDao(), context)
        upiSettlementManager = UpiSettlementManager(settlementRepository, null, friendRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    // 1. Phone number cleaning and normalization
    @Test
    fun test01_phoneCleaningAndNormalization() {
        assertEquals("9876543210", UpiValidator.cleanPhoneNumber("+91 98765-43210"))
        assertEquals("9876543210", UpiValidator.cleanPhoneNumber("+919876543210"))
        assertEquals("9876543210", UpiValidator.cleanPhoneNumber("919876543210"))
        assertEquals("9876543210", UpiValidator.cleanPhoneNumber("09876543210"))
        assertEquals("9876543210", UpiValidator.cleanPhoneNumber("9876543210"))
        assertEquals("8123456789", UpiValidator.cleanPhoneNumber(" 81234 56789 "))

        assertNull(UpiValidator.cleanPhoneNumber("12345"))
        assertNull(UpiValidator.cleanPhoneNumber(""))
        assertNull(UpiValidator.cleanPhoneNumber(null))
    }

    // 2. Phone number validity checks
    @Test
    fun test02_phoneNumberValidation() {
        assertTrue(UpiValidator.isValidPhoneNumber("9876543210"))
        assertTrue(UpiValidator.isValidPhoneNumber("+91 98765 43210"))
        assertTrue(UpiValidator.isValidPhoneNumber("08123456789"))
        assertTrue(UpiValidator.isValidPhoneNumber("7000000000"))
        assertTrue(UpiValidator.isValidPhoneNumber("6111111111"))

        // Rejects numbers starting with 0-5 (not valid Indian mobile prefixes)
        assertFalse(UpiValidator.isValidPhoneNumber("5123456789"))
        assertFalse(UpiValidator.isValidPhoneNumber("1234567890"))
        assertFalse(UpiValidator.isValidPhoneNumber("invalid-phone"))
        assertFalse(UpiValidator.isValidPhoneNumber(""))
    }

    // 3. Phone number display formatting
    @Test
    fun test03_phoneDisplayFormatting() {
        assertEquals("+91 98765 43210", UpiValidator.formatPhoneDisplay("9876543210"))
        assertEquals("+91 98765 43210", UpiValidator.formatPhoneDisplay("+91 98765-43210"))
    }

    // 4. A mobile number must never be fabricated into a VPA.
    @Test
    fun test04_phoneNumberCannotBeConvertedToVpa() {
        assertThrows(UnsupportedOperationException::class.java) {
            UpiIntentBuilder.buildPhoneNumberVpa("9876543210", UpiIntentBuilder.PHONEPE_PACKAGE)
        }
    }

    // 5. Phone-only payment URIs and intents are explicitly unsupported.
    @Test
    fun test05_phoneNumberCannotBuildPaymentUriOrIntent() {
        assertThrows(UnsupportedOperationException::class.java) {
            UpiIntentBuilder.buildPhoneNumberUpiUri("9876543210", "Rohan", 50_000L)
        }
        assertThrows(UnsupportedOperationException::class.java) {
            UpiIntentBuilder.buildPhoneNumberUpiIntent("9876543210", "Rohan", 50_000L)
        }
    }

    // 6. A phone-only recipient cannot enter the interoperable UPI intent flow.
    @Test
    fun test06_settlementIntentRejectsPhoneOnlyRecipient() = runBlocking {
        val fId = friendRepository.addFriend(Friend(name = "Aman Gupta", phoneNumber = "9876543210"))
        val friend = friendRepository.getFriendById(fId)!!

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                upiSettlementManager.initiateSettlement(friend, 75_000L, phoneNumber = "9876543210")
            }
        }
        Unit
    }

    // 12. Direct App Settlement Initiation (when external intent is rejected)
    @Test
    fun test12_directAppSettlementInitiationAndConfirmation() = runBlocking {
        val fId = friendRepository.addFriend(Friend(name = "Karan", phoneNumber = "9876543210"))
        val friend = friendRepository.getFriendById(fId)!!

        val settlementId = upiSettlementManager.initiateDirectAppSettlement(
            friend = friend,
            amountPaise = 50000L,
            targetPackage = UpiIntentBuilder.PHONEPE_PACKAGE,
            phoneNumber = "9876543210"
        )

        assertTrue(settlementId > 0L)
        val recorded = settlementRepository.getSettlementById(settlementId)
        assertNotNull(recorded)
        assertEquals(SettlementPaymentStatus.INITIATED, recorded?.upiPaymentStatus)
        assertNull(recorded?.upiReceiverVpa)
        assertFalse(recorded!!.affectsLedger)

        // User manually confirms settlement upon returning from PhonePe
        val confirmed = upiSettlementManager.confirmManuallyUnverified(settlementId)
        assertEquals(SettlementPaymentStatus.SUCCESS, confirmed.upiPaymentStatus)
        assertEquals(SettlementVerificationStatus.MANUAL_UNVERIFIED, confirmed.upiVerificationStatus)
        assertTrue(confirmed.affectsLedger)
    }
}
