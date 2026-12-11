package com.naman.rupeeflow.upi

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import java.util.Locale
import kotlin.random.Random

/**
 * Supported UPI URI compatibility variants for NPCI Linking Spec compatibility.
 * - [STANDARD]: Includes optional `tn` (transaction note) alongside `pa`, `pn`, `am`, `cu`.
 * - [MINIMAL]: Restricts payload strictly to `pa`, `pn`, `am`, `cu` (omits `tn` and `tr`)
 *   for strict PSP handlers (e.g., older BHIM/bank configurations that reject optional fields).
 */
enum class UpiUriVariant {
    STANDARD,
    MINIMAL
}

enum class UpiLaunchStrategy {
    STANDARD_TARGET,
    MINIMAL_TARGET,
    GENERIC_CHOOSER,
    QR_FALLBACK,
    MANUAL_TRANSFER
}

data class UpiLaunchCandidate(
    val strategy: UpiLaunchStrategy,
    val variant: UpiUriVariant,
    val targetPackage: String?,
    val intent: Intent,
    val uriString: String
)

data class UpiAppInfo(
    val packageName: String,
    val appName: String,
    val icon: Drawable? = null,
    val isBhim: Boolean = false,
    val isGooglePay: Boolean = false,
    val isPhonePe: Boolean = false,
    val isPaytm: Boolean = false,
    val isMobiKwik: Boolean = false,
    val isCred: Boolean = false
)

object UpiIntentBuilder {

    const val BHIM_PACKAGE = "in.org.npci.upiapp"
    const val GOOGLE_PAY_PACKAGE = "com.google.android.apps.nbu.paisa.user"
    const val PHONEPE_PACKAGE = "com.phonepe.app"
    const val PAYTM_PACKAGE = "net.one97.paytm"
    const val MOBIKWIK_PACKAGE = "com.mobikwik_new"
    const val CRED_PACKAGE = "com.cred.club"

    /**
     * Constructs a maximally-compatible UPI payment URI string for P2P friend settlements.
     *
     * Design rationale — "BHIM-safe by default":
     * NPCI mandates that P2P intent-based transactions from unsigned third-party apps
     * must be handled cautiously.  BHIM (the official NPCI PSP app) enforces the strictest
     * subset of the UPI Linking Specification.  To guarantee that the same URI works when
     * the user selects BHIM explicitly, picks it from the system chooser (targetPackage=null),
     * or uses any other PSP app, every P2P URI follows these rules:
     *
     * 1. 'pa'  — retains literal '@'; lowercase-normalized.
     * 2. 'pn'  — alphanumeric + spaces only; URI-encoded with %20 (not '+').
     * 3. 'am'  — exactly two decimal places (e.g. '500.00').
     * 4. 'cu'  — always 'INR'.
     * 5. 'tn'  — included when supplied.  It is a standard UPI payment
     *            parameter; callers can deliberately choose the minimal variant
     *            for a handler which rejects optional fields.
     * 6. 'tr'  — omitted unless explicitly provided for merchant flows.
     *            BHIM and MobiKwik treat 'tr' as a merchant-only field.
     * 7. 'mam' — never included (project requirement).
     */
    fun buildUpiUri(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        note: String,
        transactionRef: String? = null,
        targetPackage: String? = null,
        variant: UpiUriVariant = UpiUriVariant.STANDARD
    ): String {
        val cleanUpi = receiverUpiId.trim().lowercase()
        require(!cleanUpi.contains('?') && !cleanUpi.contains('&') && !cleanUpi.contains('=') && !cleanUpi.contains('#')) {
            "Unsafe characters in receiver UPI ID"
        }
        require(UpiValidator.isValidUpiId(cleanUpi)) { "Invalid receiver UPI ID: $receiverUpiId" }
        require(amountPaise > 0L) { "Payment amount must be greater than zero" }

        // ✅ Avoid a floating-point round trip for money in an external payment URI.
        val formattedAmount = "%d.%02d".format(Locale.US, amountPaise / 100L, amountPaise % 100L)

        // Sanitize Payee Name: alphanumeric and spaces only, max 50 characters (NPCI requirement)
        val cleanPn = receiverName.trim()
            .replace(Regex("""[^a-zA-Z0-9 ]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(50)
            .ifBlank { "Friend" }

        // ✅ Store query parameters in an ordered map so keys cannot duplicate.
        val params = LinkedHashMap<String, String>()
        params["pa"] = cleanUpi
        params["pn"] = Uri.encode(cleanPn)
        params["am"] = formattedAmount
        params["cu"] = "INR"

        if (variant == UpiUriVariant.STANDARD) {
            // ✅ Strip control/newline characters and URL-encode independently to prevent injection.
            val cleanNote = note.trim()
                .replace(Regex("""[\r\n\t]+"""), " ")
                .replace(Regex("""\s+"""), " ")
                .take(80)
            if (cleanNote.isNotBlank()) {
                params["tn"] = Uri.encode(cleanNote)
            }

            // Only append tr when explicitly supplied for verified merchant endpoints
            if (!transactionRef.isNullOrBlank()) {
                val cleanTr = transactionRef.trim()
                    .replace(Regex("""[^a-zA-Z0-9]"""), "")
                    .take(35)
                if (cleanTr.isNotBlank()) {
                    params["tr"] = Uri.encode(cleanTr)
                }
            }
        }

        return params.entries.joinToString(
            prefix = "upi://pay?",
            separator = "&"
        ) { (k, v) -> "$k=$v" }
    }

    /**
     * Builds the minimal interoperable NPCI URI (`pa`, `pn`, `am`, `cu` only) for controlled
     * compatibility fallback when a PSP rejects optional fields such as `tn`.
     */
    fun buildMinimalPaymentUri(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long
    ): String {
        return buildUpiUri(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            note = "",
            transactionRef = null,
            variant = UpiUriVariant.MINIMAL
        )
    }

    /**
     * Builds an ACTION_VIEW Intent targeting standard UPI handler applications.
     *
     * No explicit Intent categories are added. The Android framework automatically
     * adds CATEGORY_DEFAULT during implicit-intent resolution.
     */
    fun buildUpiIntent(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        note: String,
        transactionRef: String? = null,
        targetPackage: String? = null,
        variant: UpiUriVariant = UpiUriVariant.STANDARD
    ): Intent {
        val uriString = buildUpiUri(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            note = note,
            transactionRef = transactionRef,
            targetPackage = targetPackage,
            variant = variant
        )
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString))
        if (!targetPackage.isNullOrBlank()) {
            intent.setPackage(targetPackage.trim())
        }
        UpiDiagnostics.logIntentBuilt(Intent.ACTION_VIEW, targetPackage, uriString)
        return intent
    }

    /**
     * Builds a Generic UPI chooser intent (Intent.ACTION_VIEW with no target package).
     * Android displays the system application chooser showing all installed apps handling upi://pay.
     */
    fun buildGenericChooserIntent(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        note: String,
        variant: UpiUriVariant = UpiUriVariant.STANDARD
    ): Intent {
        return buildUpiIntent(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            note = note,
            transactionRef = null,
            targetPackage = null,
            variant = variant
        )
    }

    /**
     * A phone number is not a VPA.  This legacy API deliberately fails rather than
     * manufacturing a payee address which can send money to the wrong recipient.
     */
    @Deprecated("Use a documented app-specific UPI Number flow or manual transfer")
    fun buildPhoneNumberVpa(phoneNumber: String, targetPackage: String? = null): String {
        throw UnsupportedOperationException("A mobile number cannot be converted into a UPI ID")
    }

    @Deprecated("A mobile number cannot be encoded as a UPI payee address")
    fun buildPhoneNumberUpiUri(
        phoneNumber: String,
        receiverName: String,
        amountPaise: Long,
        note: String = "RupeeFlow Settlement",
        targetPackage: String? = null
    ): String {
        throw UnsupportedOperationException("Use manual transfer for a phone-number-only recipient")
    }

    @Deprecated("A mobile number cannot be encoded as a UPI payee address")
    fun buildPhoneNumberUpiIntent(
        phoneNumber: String,
        receiverName: String,
        amountPaise: Long,
        note: String = "RupeeFlow Settlement",
        targetPackage: String? = null
    ): Intent {
        throw UnsupportedOperationException("Use manual transfer for a phone-number-only recipient")
    }

    /**
     * Builds an explicit BHIM intent targeting in.org.npci.upiapp using [UpiUriVariant.MINIMAL]
     * (`pa`, `pn`, `am`, `cu` without optional `tn`/`tr`) for strict NPCI BHIM compatibility.
     */
    fun buildExplicitBhimIntent(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        note: String
    ): Intent {
        return buildUpiIntent(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            note = note,
            transactionRef = null,
            targetPackage = BHIM_PACKAGE,
            variant = UpiUriVariant.MINIMAL
        )
    }

    /**
     * Builds the ordered fallback ladder of launchable intents for a validated UPI ID payment:
     * 1. [UpiLaunchStrategy.STANDARD_TARGET] (selected app or implicit intent with `tn`)
     * 2. [UpiLaunchStrategy.MINIMAL_TARGET] (minimal URI omitting `tn` for strict PSP handlers)
     * 3. [UpiLaunchStrategy.GENERIC_CHOOSER] (system chooser without explicit package if targeted app fails)
     */
    fun buildFallbackLaunchLadder(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        note: String,
        targetPackage: String? = null
    ): List<UpiLaunchCandidate> {
        val cleanPkg = targetPackage?.trim()?.takeIf { it.isNotBlank() }
        val ladder = mutableListOf<UpiLaunchCandidate>()

        val standardUri = buildStandardPaymentUri(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            description = note
        )
        val minimalUri = buildMinimalPaymentUri(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise
        )

        // Strict BHIM target prefers MINIMAL first, then GENERIC_CHOOSER
        if (cleanPkg == BHIM_PACKAGE) {
            ladder.add(
                UpiLaunchCandidate(
                    strategy = UpiLaunchStrategy.MINIMAL_TARGET,
                    variant = UpiUriVariant.MINIMAL,
                    targetPackage = cleanPkg,
                    intent = Intent(Intent.ACTION_VIEW, Uri.parse(minimalUri)).apply { setPackage(cleanPkg) },
                    uriString = minimalUri
                )
            )
        } else {
            ladder.add(
                UpiLaunchCandidate(
                    strategy = UpiLaunchStrategy.STANDARD_TARGET,
                    variant = UpiUriVariant.STANDARD,
                    targetPackage = cleanPkg,
                    intent = Intent(Intent.ACTION_VIEW, Uri.parse(standardUri)).apply {
                        if (cleanPkg != null) setPackage(cleanPkg)
                    },
                    uriString = standardUri
                )
            )
            ladder.add(
                UpiLaunchCandidate(
                    strategy = UpiLaunchStrategy.MINIMAL_TARGET,
                    variant = UpiUriVariant.MINIMAL,
                    targetPackage = cleanPkg,
                    intent = Intent(Intent.ACTION_VIEW, Uri.parse(minimalUri)).apply {
                        if (cleanPkg != null) setPackage(cleanPkg)
                    },
                    uriString = minimalUri
                )
            )
        }

        if (cleanPkg != null) {
            val genericChooser = Intent.createChooser(
                Intent(Intent.ACTION_VIEW, Uri.parse(standardUri)),
                "Pay using UPI"
            )
            ladder.add(
                UpiLaunchCandidate(
                    strategy = UpiLaunchStrategy.GENERIC_CHOOSER,
                    variant = UpiUriVariant.STANDARD,
                    targetPackage = null,
                    intent = genericChooser,
                    uriString = standardUri
                )
            )
        }

        return ladder
    }

    /**
     * Checks if an intent can be resolved by any installed activity.
     */
    fun isIntentResolvable(context: Context, intent: Intent): Boolean {
        return try {
            intent.resolveActivity(context.packageManager) != null
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Returns the flattened component string of the activity that resolves this intent, or null.
     */
    fun getResolvedActivityComponent(context: Context, intent: Intent): String? {
        return try {
            intent.resolveActivity(context.packageManager)?.flattenToShortString()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Discovers all installed applications that declare an intent filter handling upi://pay.
     */
    fun getInstalledUpiApps(context: Context): List<UpiAppInfo> {
        val packageManager = context.packageManager
        val testIntent = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse("upi://pay?pa=payee@upi&pn=Payee&am=1.00&cu=INR")
        }
        val resolveInfoList: List<ResolveInfo> = try {
            val list = packageManager.queryIntentActivities(testIntent, PackageManager.MATCH_DEFAULT_ONLY)
            if (list.isEmpty()) {
                packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")), 0)
            } else {
                list
            }
        } catch (_: Exception) {
            emptyList()
        }

        val discovered = resolveInfoList.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(packageManager)?.toString() ?: pkg
            val icon = info.loadIcon(packageManager)

            UpiAppInfo(
                packageName = pkg,
                appName = label,
                icon = icon,
                isBhim = pkg == BHIM_PACKAGE,
                isGooglePay = pkg == GOOGLE_PAY_PACKAGE,
                isPhonePe = pkg == PHONEPE_PACKAGE,
                isPaytm = pkg == PAYTM_PACKAGE,
                isMobiKwik = pkg == MOBIKWIK_PACKAGE,
                isCred = pkg == CRED_PACKAGE
            )
        }.distinctBy { it.packageName }.toMutableList()

        // ✅ Verify known UPI packages actually resolve `upi://pay` before advertising them as handlers.
        val knownPackages = listOf(
            BHIM_PACKAGE to "BHIM",
            MOBIKWIK_PACKAGE to "MobiKwik",
            PHONEPE_PACKAGE to "PhonePe",
            GOOGLE_PAY_PACKAGE to "Google Pay",
            PAYTM_PACKAGE to "Paytm",
            CRED_PACKAGE to "CRED"
        )
        for ((pkg, defaultName) in knownPackages) {
            if (discovered.none { it.packageName == pkg }) {
                try {
                    val pkgIntent = Intent(testIntent).setPackage(pkg)
                    val pkgResolved = packageManager.queryIntentActivities(pkgIntent, PackageManager.MATCH_DEFAULT_ONLY)
                    if (pkgResolved.isNotEmpty()) {
                        val firstResolve = pkgResolved.first()
                        val label = firstResolve.loadLabel(packageManager)?.toString()?.ifBlank { defaultName } ?: defaultName
                        val icon = firstResolve.loadIcon(packageManager)
                        discovered.add(
                            UpiAppInfo(
                                packageName = pkg,
                                appName = label,
                                icon = icon,
                                isBhim = pkg == BHIM_PACKAGE,
                                isGooglePay = pkg == GOOGLE_PAY_PACKAGE,
                                isPhonePe = pkg == PHONEPE_PACKAGE,
                                isPaytm = pkg == PAYTM_PACKAGE,
                                isMobiKwik = pkg == MOBIKWIK_PACKAGE,
                                isCred = pkg == CRED_PACKAGE
                            )
                        )
                    }
                } catch (_: Exception) {
                    // Package does not advertise a verified UPI handler or is inaccessible
                }
            }
        }

        return discovered
    }

    /**
     * Checks if any UPI-compatible application is installed.
     */
    fun isAnyUpiAppInstalled(context: Context): Boolean {
        return getInstalledUpiApps(context).isNotEmpty()
    }

    /**
     * Retrieves the application launcher intent for the specified package (e.g. PhonePe or BHIM).
     * Used when external UPI intents are blocked or rejected by the target application's security policies.
     */
    fun getAppLaunchIntent(context: Context, packageName: String): Intent? {
        return try {
            context.packageManager.getLaunchIntentForPackage(packageName)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Checks if a specific application package is installed on the user's device.
     */
    fun isAppInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Checks if PhonePe is installed on the user's device.
     */
    fun isPhonePeInstalled(context: Context): Boolean = isAppInstalled(context, PHONEPE_PACKAGE)

    /**
     * Checks if BHIM is installed on the user's device.
     */
    fun isBhimInstalled(context: Context): Boolean = isAppInstalled(context, BHIM_PACKAGE)

    /**
     * Generates a unique, collision-resistant transaction reference string.
     */
    fun generateTransactionReference(): String {
        val timestamp = System.currentTimeMillis()
        val randomSuffix = Random.nextInt(1000, 9999)
        return "RF${timestamp}${randomSuffix}"
    }

    /**
     * Builds the standard interoperable UPI URI. `tn` is included when the caller
     * supplies a description; local internal identifiers are never sent as `tr`.
     */
    fun buildStandardPaymentUri(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        description: String = "",
        transactionRef: String? = null,
        merchantCode: String? = null
    ): String {
        return buildUpiUri(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            note = description,
            // `transactionRef` is local correlation only for P2P; do not transmit it.
            transactionRef = null
        )
    }

    /**
     * Builds a standard ACTION_VIEW Intent (targeting a specific UPI app if provided,
     * otherwise leaving package null for the system UPI chooser).
     */
    fun buildStandardPaymentIntent(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        description: String = "",
        transactionRef: String? = null,
        merchantCode: String? = null,
        targetPackage: String? = null,
        variant: UpiUriVariant = UpiUriVariant.STANDARD
    ): Intent {
        val cleanPkg = targetPackage?.trim()?.takeIf { it.isNotBlank() }
        val uriString = buildUpiUri(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            note = description,
            // `transactionRef` is local correlation only for P2P; do not transmit it.
            transactionRef = null,
            targetPackage = cleanPkg,
            variant = variant
        )
        return Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
            if (cleanPkg != null) {
                setPackage(cleanPkg)
            }
        }
    }

    fun buildMinimalPaymentIntent(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        targetPackage: String? = null
    ): Intent {
        return buildStandardPaymentIntent(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            description = "",
            targetPackage = targetPackage,
            variant = UpiUriVariant.MINIMAL
        )
    }

    fun buildPaymentChooserIntent(
        receiverUpiId: String,
        receiverName: String,
        amountPaise: Long,
        description: String = "",
        transactionRef: String? = null,
        merchantCode: String? = null,
        targetPackage: String? = null,
        chooserTitle: String = "Pay using UPI",
        variant: UpiUriVariant = UpiUriVariant.STANDARD
    ): Intent {
        val baseIntent = buildStandardPaymentIntent(
            receiverUpiId = receiverUpiId,
            receiverName = receiverName,
            amountPaise = amountPaise,
            description = description,
            transactionRef = transactionRef,
            merchantCode = merchantCode,
            targetPackage = targetPackage,
            variant = variant
        )
        return if (!targetPackage.isNullOrBlank()) {
            baseIntent
        } else {
            Intent.createChooser(baseIntent, chooserTitle)
        }
    }
}
