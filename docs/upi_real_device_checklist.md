# RupeeFlow UPI Real-Device Compatibility Verification Checklist

Because offline unit and Robolectric tests cannot invoke live banking apps or real NPCI PSP switch endpoints, verify each installed UPI app physically on an Android device before shipping release builds:

| UPI App | Package Name | Explicit Intent (`STANDARD` w/ `tn`) | Minimal Fallback (`MINIMAL` w/o `tn`) | System Chooser | VPA / Amount Pre-fill | PIN Prompt Reached | Return Callback (`RESULT_OK` / `RESULT_CANCELED`) | Stays `Verification pending` Before Bank SMS/Email | Bank SMS/Email Reconciles In-Place Without Duplicate |
|---|---|---|---|---|---|---|---|---|---|
| **Google Pay** | `com.google.android.apps.nbu.paisa.user` | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify |
| **PhonePe** | `com.phonepe.app` | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify |
| **Paytm** | `net.one97.paytm` | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify |
| **BHIM (NPCI)** | `in.org.npci.upiapp` | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify |
| **MobiKwik / CRED / Amazon Pay** | `com.mobikwik_new` / `com.cred.club` / `in.amazon.mShop.android.shopping` | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify | [ ] Verify |

## Additional Scenarios to Check Physically

1. **QR Code Fallback (Verified VPA only)**
   - [ ] Scan / Share generated UPI QR to GPay/PhonePe/Paytm/BHIM -> verify recipient VPA, exact INR amount (`0.00`), and note pre-fill properly.
2. **Phone Number Flow (Split Pro)**
   - [ ] Enter 10-digit phone number -> confirm RupeeFlow never fabricates `@ybl`/`@upi`, copies phone number cleanly, opens PhonePe or BHIM manually, and shows `Manual verification required`.
3. **Abandonment & Failure Safety**
   - [ ] Press Back / cancel UPI PIN inside external UPI app -> confirm status returns `Payment cancelled` or `Verification pending`, and **does NOT** debit ledger or mark `Payment successful`.
   - [ ] Disconnect internet / fail payment in PSP -> confirm status marks `Payment failed` or stays pending, zero duplicate expenses created.
4. **Bank Alert Late Arrival**
   - [ ] After real INR debit SMS/Gmail alert arrives with bank UTR -> confirm pending transaction/settlement transitions to `Payment successful` (`AUTOMATIC_VERIFIED`) without duplicating the row.
5. **Privacy Check (`Logcat -s RupeeFlowUPI`)**
   - [ ] Inspect logs during a full payment -> confirm parameter names, target packages, state transitions, and rejection reasons log cleanly with **zero VPAs, phone numbers, UTRs, or bank SMS bodies**.
