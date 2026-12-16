package com.naman.rupeeflow.upi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.naman.rupeeflow.domain.model.Category
import com.naman.rupeeflow.domain.util.CurrencyUtils
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class ParsedUpiQr(
    val rawPayload: String,
    val recipientUpiId: String,
    val recipientName: String,
    val amountPaise: Long? = null,
    val formattedAmount: String? = null,
    val transactionNote: String? = null,
    val merchantCode: String? = null,
    val transactionRef: String? = null,
    val currency: String = "INR",
    // ✅ Tracks whether QR explicitly provided `pn`; missing names are left blank for user entry
    val hasExplicitMerchantName: Boolean = recipientName.isNotBlank(),
    val transactionIdParam: String? = null,
    val isDynamicQr: Boolean = amountPaise != null || !transactionRef.isNullOrBlank() || !transactionIdParam.isNullOrBlank()
)

sealed interface UpiQrParseOutcome {
    data class Success(val parsed: ParsedUpiQr) : UpiQrParseOutcome
    data class Failure(val reason: String) : UpiQrParseOutcome
}

/**
 * Parses NPCI / BHIM / GPay / PhonePe / Paytm / BharatQR UPI payloads (`upi://pay?...`)
 * and decodes QR codes offline from bitmaps or Android content URIs using ZXing.
 */
object UpiQrCodeParser {

    private const val MAX_DECODE_DIMENSION = 1280

    fun parseUriPayload(rawPayload: String?): ParsedUpiQr? {
        return (parseQrWithOutcome(rawPayload) as? UpiQrParseOutcome.Success)?.parsed
    }

    /**
     * ✅ Parses a scanned or decoded UPI QR string and returns either a validated [ParsedUpiQr]
     * or a user-facing error reason without inventing missing merchant information.
     */
    fun parseQrWithOutcome(rawPayload: String?): UpiQrParseOutcome {
        val trimmed = rawPayload?.trim()?.takeIf { it.isNotBlank() }
            ?: return UpiQrParseOutcome.Failure("Could not read QR content. Please try scanning again.")

        val queryString = when {
            trimmed.startsWith("upi://pay", ignoreCase = true) -> {
                trimmed.substringAfter('?', "")
            }
            trimmed.contains("pa=", ignoreCase = true) && !trimmed.contains("://") -> {
                trimmed.trimStart('?')
            }
            else -> {
                return UpiQrParseOutcome.Failure("This QR code is not a valid UPI payment QR.")
            }
        }
        if (queryString.isBlank()) {
            return UpiQrParseOutcome.Failure("UPI QR code does not contain payment parameters.")
        }

        val params = parseQueryParams(queryString)
        val rawPa = params["pa"]?.trim()?.lowercase(Locale.ROOT)
            ?: return UpiQrParseOutcome.Failure("Merchant UPI ID is missing from this QR code.")
        if (!UpiValidator.isValidUpiId(rawPa)) {
            return UpiQrParseOutcome.Failure("Merchant UPI ID in QR is invalid: $rawPa")
        }

        val rawCurrency = params["cu"]?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: "INR"
        if (rawCurrency != "INR") {
            return UpiQrParseOutcome.Failure("Only INR UPI payments are supported (found $rawCurrency).")
        }

        // ✅ Never invent a merchant name from the UPI ID; keep blank when `pn` is omitted.
        val explicitPn = params["pn"]
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.take(50)
            ?.takeIf { it.isNotBlank() }

        val rawAm = params["am"]?.trim()?.takeIf { it.isNotBlank() }
        val amountPaise = rawAm?.let { amtStr ->
            CurrencyUtils.parseInputToPaiseOrNull(amtStr)?.takeIf { it > 0L }
        }
        val formattedAmount = amountPaise?.let { paise ->
            if (paise % 100L == 0L) {
                (paise / 100L).toString()
            } else {
                String.format(Locale.US, "%.2f", paise / 100.0)
            }
        }

        val note = params["tn"]
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.take(80)
            ?.takeIf { it.isNotBlank() }

        val mc = params["mc"]
            ?.filter(Char::isDigit)
            ?.take(4)
            ?.takeIf { it.length == 4 }

        val tr = params["tr"]
            ?.trim()
            ?.take(35)
            ?.takeIf { it.isNotBlank() }

        val tid = params["tid"]
            ?.trim()
            ?.take(35)
            ?.takeIf { it.isNotBlank() }

        return UpiQrParseOutcome.Success(
            ParsedUpiQr(
                rawPayload = trimmed,
                recipientUpiId = rawPa,
                recipientName = explicitPn.orEmpty(),
                amountPaise = amountPaise,
                formattedAmount = formattedAmount,
                transactionNote = note,
                merchantCode = mc,
                transactionRef = tr,
                currency = rawCurrency,
                hasExplicitMerchantName = explicitPn != null,
                transactionIdParam = tid,
                isDynamicQr = amountPaise != null || tr != null || tid != null
            )
        )
    }

    /**
     * Suggests a matching expense category ID based on scanned Merchant Category Code (`mc`)
     * or merchant name / VPA keywords. Returns null if no confident match exists.
     */
    fun suggestCategoryId(parsed: ParsedUpiQr, categories: List<Category>): Long? {
        if (categories.isEmpty()) return null

        val targetName = when (parsed.merchantCode) {
            "5812", "5813", "5814", "5462" -> "Food"
            "5411", "5422", "5441", "5451", "5499" -> "Groceries"
            "4111", "4112", "4121", "4131", "4784", "4789", "5541", "5542", "7523" -> "Transportation"
            "4511", "4722", "7011" -> "Travel"
            "5912", "8011", "8021", "8042", "8062", "8099" -> "Health"
            "4814", "4899", "4900" -> "Utilities"
            "5311", "5331", "5611", "5621", "5651", "5661", "5691", "5732", "5941", "5999" -> "Shopping"
            "7832", "7841", "7922", "7941", "7991", "7996" -> "Entertainment"
            "8211", "8220", "8244", "8299", "5942" -> "Education"
            else -> null
        }

        if (targetName != null) {
            categories.firstOrNull { it.name.equals(targetName, ignoreCase = true) }?.let { return it.id }
        }

        val searchText = "${parsed.recipientName} ${parsed.recipientUpiId}".lowercase(Locale.ROOT)
        val keywordCategory = when {
            listOf("swiggy", "zomato", "cafe", "coffee", "chai", "tea", "bakery", "restaurant", "biryani", "pizza", "food")
                .any { searchText.contains(it) } -> "Food"
            listOf("blinkit", "zepto", "instamart", "bigbasket", "grocery", "kirana", "mart", "supermarket", "dairy")
                .any { searchText.contains(it) } -> "Groceries"
            listOf("uber", "ola", "rapido", "metro", "petrol", "fuel", "indian oil", "hpcl", "bpcl", "toll")
                .any { searchText.contains(it) } -> "Transportation"
            listOf("pharmacy", "medical", "chemist", "apollo", "hospital", "clinic")
                .any { searchText.contains(it) } -> "Health"
            listOf("airtel", "jio", "vi", "bescom", "electricity", "broadband", "gas", "bill")
                .any { searchText.contains(it) } -> "Utilities"
            listOf("amazon", "flipkart", "myntra", "store", "retail")
                .any { searchText.contains(it) } -> "Shopping"
            else -> null
        }

        return keywordCategory?.let { name ->
            categories.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id
        }
    }

    fun decodeQrFromUri(context: Context, uri: Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while (
                bounds.outWidth / sampleSize > MAX_DECODE_DIMENSION ||
                bounds.outHeight / sampleSize > MAX_DECODE_DIMENSION
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            try {
                decodeQrFromBitmap(bitmap)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        val scaled = if (bitmap.width > MAX_DECODE_DIMENSION || bitmap.height > MAX_DECODE_DIMENSION) {
            val ratio = minOf(
                MAX_DECODE_DIMENSION.toFloat() / bitmap.width.toFloat(),
                MAX_DECODE_DIMENSION.toFloat() / bitmap.height.toFloat()
            )
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }

        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true
        )
        val reader = MultiFormatReader().apply { setHints(hints) }

        return try {
            decodeSource(reader, scaled)
                ?: run {
                    // Try center crop for camera photos of QR standees
                    val cropW = (scaled.width * 0.72f).toInt().coerceAtLeast(1)
                    val cropH = (scaled.height * 0.72f).toInt().coerceAtLeast(1)
                    val cropX = ((scaled.width - cropW) / 2).coerceAtLeast(0)
                    val cropY = ((scaled.height - cropH) / 2).coerceAtLeast(0)
                    val cropped = Bitmap.createBitmap(scaled, cropX, cropY, cropW, cropH)
                    try {
                        decodeSource(reader, cropped)
                    } finally {
                        if (!cropped.isRecycled) cropped.recycle()
                    }
                }
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    private fun decodeSource(reader: MultiFormatReader, bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)

        return try {
            reader.reset()
            reader.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: Exception) {
            try {
                reader.reset()
                reader.decode(BinaryBitmap(HybridBinarizer(source.invert()))).text
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = decodeComponent(rawKey).lowercase(Locale.ROOT).trim()
            if (key.isNotBlank() && !map.containsKey(key)) {
                map[key] = decodeComponent(rawVal)
            }
        }
        return map
    }

    private fun decodeComponent(value: String): String {
        return try {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            value
        }
    }
}
