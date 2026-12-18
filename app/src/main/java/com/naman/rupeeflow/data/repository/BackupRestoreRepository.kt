package com.naman.rupeeflow.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.entity.*
import com.naman.rupeeflow.domain.ledger.LedgerCalculator
import com.naman.rupeeflow.domain.matching.MerchantNormalizer
import com.naman.rupeeflow.domain.model.*
import com.naman.rupeeflow.domain.util.CurrencyUtils
import com.naman.rupeeflow.domain.util.DateTimeUtils
import com.naman.rupeeflow.domain.util.ExpenseAllocationCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupPreview(
    val isValid: Boolean,
    val appName: String = "",
    val version: Int = 1,
    val exportTimestamp: Long = 0L,
    val categoriesCount: Int = 0,
    val friendsCount: Int = 0,
    val groupsCount: Int = 0,
    val transactionsCount: Int = 0,
    val settlementsCount: Int = 0,
    val inputUsageCount: Int = 0,
    val imagesCount: Int = 0,
    val totalVolumePaise: Long = 0L,
    val savingsGoalsCount: Int = 0,
    val isEncrypted: Boolean = false,
    val errorMessage: String? = null
)

class BackupRestoreRepository(
    private val database: RupeeFlowDatabase,
    private val transactionRepository: TransactionRepository,
    private val friendRepository: FriendRepository,
    private val settlementRepository: SettlementRepository,
    private val categoryRepository: CategoryRepository,
    private val friendGroupRepository: FriendGroupRepository? = null,
    private val context: Context? = null
) {

    companion object {
        const val CURRENT_BACKUP_VERSION = 6
        const val BACKUP_APP_NAME = "RupeeFlow"
        const val MAX_BACKUP_FILE_BYTES = 50 * 1024 * 1024 // 50MB protection limit
        const val MIN_PASSWORD_LENGTH = 12
        const val LEGACY_MIN_PASSWORD_LENGTH = 6
        const val MIN_PBKDF2_ITERATIONS = 10_000
        const val MAX_PBKDF2_ITERATIONS = 2_000_000
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
        const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
        const val CIPHER_ALGORITHM = "AES/GCM/NoPadding"
        const val GCM_TAG_LENGTH = 128
        const val SALT_LENGTH = 16
        const val IV_LENGTH = 12
        const val MAX_ATTACHMENT_FILENAME_LENGTH = 128
        const val MAX_IMAGE_FILE_BYTES = 10 * 1024 * 1024 // 10MB per image limit
    }

    /**
     * Strict validator for imported backup attachment keys and image filenames.
     * Prevents path traversal, directory breakouts, database/preferences overwrite,
     * null-byte injection, and execution of unsafe file types.
     */
    object AttachmentFilenameValidator {
        private val ALLOWED_FILENAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_.-]*$")
        // Support image and PDF document attachments in backup/restore validator
        private val VALID_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bin", "pdf")

        fun isValidFilename(name: String?): Boolean {
            if (name.isNullOrBlank()) return false
            if (name.length > MAX_ATTACHMENT_FILENAME_LENGTH) return false
            if (name.contains('\u0000') || name.any { it.isISOControl() }) return false
            if (name.contains('/') || name.contains('\\')) return false
            if (name.contains("..")) return false
            if (name.startsWith(".")) return false
            if (!ALLOWED_FILENAME_REGEX.matches(name)) return false

            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext.isNotEmpty() && ext !in VALID_IMAGE_EXTENSIONS) return false
            return true
        }

        fun isContainedWithin(destFile: File, allowedDir: File): Boolean {
            return try {
                val canonicalDest = destFile.canonicalFile
                val canonicalAllowed = allowedDir.canonicalFile
                val destPath = canonicalDest.toPath().normalize()
                val allowedPath = canonicalAllowed.toPath().normalize()

                destPath.startsWith(allowedPath) && !java.nio.file.Files.isSymbolicLink(canonicalDest.toPath())
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Complete export covering all entities, groups, memberships, smart rankings,
     * and portable image binary payloads.
     */
    suspend fun exportToJson(): String = withContext(Dispatchers.IO) {
        val images = JSONObject()
        var attachmentBytes = 0L
        fun embedImage(path: String?): String? {
            if (path.isNullOrBlank() || context == null) return null
            val file = File(path).canonicalFile
            if (!file.isFile || file.length() == 0L) return null
            val allowed = listOf("receipts", "profiles", "groups", "trips", "savings")
                .any { AttachmentFilenameValidator.isContainedWithin(file, File(context.filesDir, it)) }
            require(allowed) { "Attachment is outside app attachment storage" }
            if (!file.isFile || file.length() == 0L) return null
            require(file.length() <= MAX_IMAGE_FILE_BYTES) { "Attachment exceeds backup limit" }
            require(AttachmentFilenameValidator.isValidFilename(file.name)) { "Invalid attachment filename" }
            if (!images.has(file.name)) {
                val bytes = file.inputStream().use { it.readBytes() }
                attachmentBytes += bytes.size
                require(attachmentBytes <= MAX_BACKUP_FILE_BYTES / 2) { "Attachments exceed portable backup limit" }
                images.put(file.name, Base64.getEncoder().encodeToString(bytes))
            }
            return file.name
        }
        val root = database.withTransaction {
            DatabaseBackupCodec.export(database.openHelper.writableDatabase, ::embedImage)
        }
        root.put("version", CURRENT_BACKUP_VERSION)
        root.put("appName", BACKUP_APP_NAME)
        root.put("exportTimestamp", System.currentTimeMillis())
        root.put("images", images)
        val json = root.toString(2)
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_BACKUP_FILE_BYTES * 3 / 4) {
            "Backup is too large to restore safely"
        }
        json
    }

    /**
     * Exports an authenticated AES-256-GCM encrypted backup envelope protected by a password.
     */
    suspend fun exportEncryptedBackup(password: String): String = withContext(Dispatchers.IO) {
        require(password.length >= MIN_PASSWORD_LENGTH) {
            "Backup password must be at least $MIN_PASSWORD_LENGTH characters for strong encryption (provided: ${password.length})"
        }
        val plainJson = exportToJson()

        val salt = ByteArray(SALT_LENGTH).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LENGTH).also { SecureRandom().nextBytes(it) }

        val passwordChars = password.toCharArray()
        var keyBytes: ByteArray? = null
        try {
            val keySpec = PBEKeySpec(passwordChars, salt, DEFAULT_PBKDF2_ITERATIONS, 256)
            val secretKeyFactory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            keyBytes = secretKeyFactory.generateSecret(keySpec).encoded
            keySpec.clearPassword()
            val secretKey = SecretKeySpec(keyBytes, "AES")

            val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH, iv))
            val ciphertext = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))

            val envelope = JSONObject().apply {
                put("appName", BACKUP_APP_NAME)
                put("version", CURRENT_BACKUP_VERSION)
                put("encrypted", true)
                put("kdf", KDF_ALGORITHM)
                put("iterations", DEFAULT_PBKDF2_ITERATIONS)
                put("salt", Base64.getEncoder().encodeToString(salt))
                put("iv", Base64.getEncoder().encodeToString(iv))
                put("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
                put("exportTimestamp", System.currentTimeMillis())
            }

            envelope.toString(2)
        } finally {
            passwordChars.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    /**
     * Decrypts an authenticated encrypted backup envelope using user password.
     * Enforces strict iteration bounds [10,000 .. 2,000,000], salt length (16 bytes),
     * IV length (12 bytes), and pre-validates Base64 encoding to prevent DoS.
     * Preserves backward compatibility with legacy backups (65,536 iterations).
     */
    fun decryptBackup(envelopeJson: String, password: String): String {
        require(envelopeJson.length <= MAX_BACKUP_FILE_BYTES) { "Backup exceeds maximum supported file size (50MB)" }
        val root: JSONObject
        try {
            root = JSONObject(envelopeJson)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed encrypted backup payload: invalid JSON", e)
        }
        require(root.optBoolean("encrypted", false)) { "Not an encrypted backup file" }

        val kdf = root.optString("kdf", KDF_ALGORITHM)
        require(kdf == KDF_ALGORITHM) { "Unsupported KDF algorithm: $kdf. Expected: $KDF_ALGORITHM" }

        val iterations = root.optInt("iterations", DEFAULT_PBKDF2_ITERATIONS)
        require(iterations >= MIN_PBKDF2_ITERATIONS) {
            "PBKDF2 iteration count too low ($iterations). Minimum required: $MIN_PBKDF2_ITERATIONS"
        }
        require(iterations <= MAX_PBKDF2_ITERATIONS) {
            "Excessively large PBKDF2 iteration count ($iterations). Maximum allowed: $MAX_PBKDF2_ITERATIONS"
        }

        require(root.has("salt")) { "Missing salt in encrypted backup envelope" }
        require(root.has("iv")) { "Missing IV in encrypted backup envelope" }
        require(root.has("ciphertext")) { "Missing ciphertext in encrypted backup envelope" }

        val salt = try {
            Base64.getDecoder().decode(root.getString("salt"))
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Base64 encoding in salt", e)
        }
        require(salt.size == SALT_LENGTH) { "Invalid salt length: ${salt.size} bytes (expected $SALT_LENGTH)" }

        val iv = try {
            Base64.getDecoder().decode(root.getString("iv"))
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Base64 encoding in IV", e)
        }
        require(iv.size == IV_LENGTH) { "Invalid IV length: ${iv.size} bytes (expected $IV_LENGTH)" }

        val ciphertext = try {
            Base64.getDecoder().decode(root.getString("ciphertext"))
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid Base64 encoding in ciphertext", e)
        }
        require(ciphertext.isNotEmpty()) { "Empty ciphertext payload" }

        val passwordChars = password.toCharArray()
        var keyBytes: ByteArray? = null
        try {
            val keySpec = PBEKeySpec(passwordChars, salt, iterations, 256)
            val secretKeyFactory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            keyBytes = secretKeyFactory.generateSecret(keySpec).encoded
            keySpec.clearPassword()
            val secretKey = SecretKeySpec(keyBytes, "AES")

            val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH, iv))
            val decryptedBytes = cipher.doFinal(ciphertext)

            return String(decryptedBytes, Charsets.UTF_8)
        } finally {
            passwordChars.fill('\u0000')
            keyBytes?.fill(0)
        }
    }

    /**
     * Inspects and validates a backup before restoring, returning structured preview info.
     */
    fun inspectBackup(content: String, password: String? = null): BackupPreview {
        return try {
            if (content.length > MAX_BACKUP_FILE_BYTES) {
                return BackupPreview(isValid = false, errorMessage = "Backup file exceeds maximum allowed size (50MB)")
            }

            val root = JSONObject(content)
            val isEncrypted = root.optBoolean("encrypted", false)

            if (isEncrypted) {
                if (password.isNullOrBlank()) {
                    return BackupPreview(
                        isValid = true,
                        appName = root.optString("appName", BACKUP_APP_NAME),
                        version = root.optInt("version", 1),
                        isEncrypted = true,
                        exportTimestamp = root.optLong("exportTimestamp", 0L)
                    )
                }
                val decrypted = decryptBackup(content, password)
                return inspectBackup(decrypted, null)
            }

            val app = root.optString("appName").takeIf { it.isNotBlank() } ?: root.optString("app")
            if (app != BACKUP_APP_NAME) {
                return BackupPreview(isValid = false, errorMessage = "Invalid backup format: Not a RupeeFlow backup")
            }

            val version = root.optInt("version", 1)
            require(version in 1..CURRENT_BACKUP_VERSION) { "Unsupported backup version" }
            val timestamp = root.optLong("exportTimestamp", 0L)
            val catCount = root.optJSONArray("categories")?.length() ?: 0
            val friendCount = root.optJSONArray("friends")?.length() ?: 0
            val groupCount = root.optJSONArray("friend_groups")?.length() ?: 0
            val txnsArray = root.optJSONArray("transactions")
            val txnCount = txnsArray?.length() ?: 0
            val setCount = root.optJSONArray("settlements")?.length() ?: 0
            val inputUsageCount = root.optJSONArray("input_usage")?.length() ?: 0
            val imagesCount = root.optJSONObject("images")?.length() ?: 0
            val savingsGoalsCount = root.optJSONArray("savings_goals")?.length() ?: 0

            var totalVolume = 0L
            if (txnsArray != null) {
                for (i in 0 until txnsArray.length()) {
                    totalVolume += txnsArray.getJSONObject(i).optLong("amountPaise", 0L)
                }
            }

            BackupPreview(
                isValid = true,
                appName = BACKUP_APP_NAME,
                version = version,
                exportTimestamp = timestamp,
                categoriesCount = catCount,
                friendsCount = friendCount,
                groupsCount = groupCount,
                transactionsCount = txnCount,
                settlementsCount = setCount,
                inputUsageCount = inputUsageCount,
                imagesCount = imagesCount,
                totalVolumePaise = totalVolume,
                savingsGoalsCount = savingsGoalsCount,
                isEncrypted = false
            )
        } catch (e: Exception) {
            BackupPreview(isValid = false, errorMessage = e.localizedMessage ?: "Invalid or corrupted backup")
        }
    }

    /**
     * Stages attachments at unique private paths before committing all database records together.
     * Failure leaves the live database unchanged; process death may leave unreferenced private files.
     */
    suspend fun restoreFromJson(jsonString: String): Boolean = withContext(Dispatchers.IO) {
        if (jsonString.length > MAX_BACKUP_FILE_BYTES) return@withContext false

        val root: JSONObject
        try {
            root = JSONObject(jsonString)
            val app = root.optString("appName").takeIf { it.isNotBlank() } ?: root.optString("app")
            if (app != BACKUP_APP_NAME || root.optInt("version", 1) !in 1..CURRENT_BACKUP_VERSION) {
                return@withContext false
            }
            if (root.optInt("version", 1) >= 6 && root.optString("format") != DatabaseBackupCodec.FORMAT) {
                return@withContext false
            }
            BackupDomainValidation.validate(root)
        } catch (_: Exception) {
            return@withContext false
        }

        // 1. Temporary Staging Directory for atomic extraction
        val stagingDir = if (context != null) {
            File(context.filesDir, "staging_restore_${System.currentTimeMillis()}_${SecureRandom().nextInt(100000)}").apply {
                mkdirs()
            }
        } else null

        var committed = false
        val createdFiles = mutableListOf<File>()
        val stagedImageMap = mutableMapOf<String, File>() // key -> stagedFile
        val targetDestinationMap = mutableMapOf<String, File>() // key -> finalDestFile
        val restoredImagePaths = mutableMapOf<String, String>() // key -> finalAbsolutePath

        try {
            if (root.has("images") && context != null && stagingDir != null) {
                val imagesObj = root.getJSONObject("images")
                val filesDir = context.filesDir.canonicalFile
                val dbDir = context.getDatabasePath("rupeeflow.db").parentFile?.canonicalFile

                val keys = imagesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    // Strict filename validation: Reject traversal, separators, control chars, dangerous extensions
                    if (!AttachmentFilenameValidator.isValidFilename(key)) {
                        continue
                    }

                    val b64 = imagesObj.optString(key)
                    if (b64.isBlank()) continue

                    val bytes = try {
                        val decoded = Base64.getDecoder().decode(b64)
                        if (decoded.size > MAX_IMAGE_FILE_BYTES) continue
                        decoded
                    } catch (_: Exception) {
                        continue
                    }

                    val subDirName = when {
                        key.startsWith("bill_") -> "receipts"
                        key.startsWith("group_") -> "groups"
                        else -> "profiles"
                    }

                    val destDir = File(filesDir, subDirName).canonicalFile
                    // Verify directory remains inside application files directory
                    if (!destDir.toPath().normalize().startsWith(filesDir.toPath().normalize())) {
                        continue
                    }
                    if (dbDir != null && destDir.toPath().normalize().startsWith(dbDir.toPath().normalize())) {
                        continue
                    }

                    val prefix = when (subDirName) { "receipts" -> "bill"; "groups" -> "group"; else -> "profile" }
                    val extension = key.substringAfterLast('.', "bin")
                    val destFile = File(destDir, "${prefix}_restored_${java.util.UUID.randomUUID()}.$extension").canonicalFile
                    // Verify file canonical path remains strictly inside destDir and is not a symlink
                    if (!AttachmentFilenameValidator.isContainedWithin(destFile, destDir)) {
                        continue
                    }

                    // Write into temporary staging directory first
                    val stagedFile = File(stagingDir, "${System.currentTimeMillis()}_$key")
                    FileOutputStream(stagedFile).use { it.write(bytes); it.fd.sync() }

                    stagedImageMap[key] = stagedFile
                    targetDestinationMap[key] = destFile
                    restoredImagePaths[key] = destFile.absolutePath
                }
            }

            fun resolveImagePath(portableKeyOrPath: String?): String? {
                if (portableKeyOrPath.isNullOrBlank()) return null
                val restored = restoredImagePaths[portableKeyOrPath] ?: restoredImagePaths[File(portableKeyOrPath).name]
                require(restored != null || root.optString("format") != DatabaseBackupCodec.FORMAT) {
                    "Backup attachment is missing or corrupted"
                }
                return restored
            }

            // Finalize new, uniquely named files before publishing their database references.
            // Existing attachments are never overwritten. A process death can leave an orphan
            // private file, but cannot make a committed row reference an unfinished attachment.
            for ((key, stagedFile) in stagedImageMap) {
                val finalFile = targetDestinationMap.getValue(key)
                require(finalFile.parentFile!!.isDirectory || finalFile.parentFile!!.mkdirs())
                java.nio.file.Files.move(stagedFile.toPath(), finalFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                createdFiles += finalFile
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
              database.withTransaction {
                if (root.optString("format") == DatabaseBackupCodec.FORMAT) {
                    DatabaseBackupCodec.restore(database.openHelper.writableDatabase, root, ::resolveImagePath)
                    return@withTransaction
                }
                // 1. Restore Categories
                if (root.has("categories")) {
                    val catArray = root.getJSONArray("categories")
                    for (i in 0 until catArray.length()) {
                        val obj = catArray.getJSONObject(i)
                        val cat = CategoryEntity(
                            id = obj.optLong("id", 0L),
                            name = obj.getString("name"),
                            iconName = obj.optString("iconName", "category"),
                            colorHex = obj.optString("colorHex", "#3B82F6"),
                            isDefault = obj.optBoolean("isDefault", false)
                        )
                        database.categoryDao().insertCategory(cat)
                    }
                }

                // 2. Restore Friends
                if (root.has("friends")) {
                    val friendArray = root.getJSONArray("friends")
                    for (i in 0 until friendArray.length()) {
                        val obj = friendArray.getJSONObject(i)
                        val profilePath = resolveImagePath(obj.optString("profileImagePath").takeIf { it.isNotBlank() })
                        val friendEntity = FriendEntity(
                            id = obj.optLong("id", 0L),
                            name = obj.getString("name"),
                            phoneNumber = obj.optString("phoneNumber").takeIf { it.isNotBlank() },
                            email = obj.optString("email").takeIf { it.isNotBlank() },
                            notes = obj.optString("notes").takeIf { it.isNotBlank() },
                            profileImagePath = profilePath,
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            isArchived = obj.optBoolean("isArchived", false),
                            upiId = obj.optString("upiId").takeIf { it.isNotBlank() },
                            upiVerifiedName = obj.optString("upiVerifiedName").takeIf { it.isNotBlank() },
                            upiVerificationStatus = runCatching {
                                FriendUpiVerificationStatus.valueOf(obj.getString("upiVerificationStatus"))
                            }.getOrDefault(FriendUpiVerificationStatus.UNVERIFIED),
                            upiLastUpdated = obj.optLong("upiLastUpdated", -1L).takeIf { it > 0 }
                        )
                        database.friendDao().insertFriend(friendEntity)
                    }
                }

                // 3. Restore Friend Groups
                if (root.has("friend_groups")) {
                    val groupArray = root.getJSONArray("friend_groups")
                    for (i in 0 until groupArray.length()) {
                        val obj = groupArray.getJSONObject(i)
                        val groupImagePath = resolveImagePath(obj.optString("groupImagePath").takeIf { it.isNotBlank() })
                        val groupEntity = FriendGroupEntity(
                            id = obj.optLong("id", 0L),
                            name = obj.getString("name"),
                            iconName = obj.optString("iconName").takeIf { it.isNotBlank() },
                            colorHex = obj.optString("colorHex").takeIf { it.isNotBlank() },
                            groupImagePath = groupImagePath,
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                        database.friendGroupDao().insertGroup(groupEntity)
                    }
                }

                // 4. Restore Friend Group Members
                if (root.has("friend_group_members")) {
                    val memberArray = root.getJSONArray("friend_group_members")
                    val memberList = mutableListOf<FriendGroupMemberEntity>()
                    for (i in 0 until memberArray.length()) {
                        val obj = memberArray.getJSONObject(i)
                        val gId = obj.getLong("groupId")
                        val fId = obj.getLong("friendId")
                        if (gId > 0 && fId > 0) {
                            memberList.add(
                                FriendGroupMemberEntity(
                                    groupId = gId,
                                    friendId = fId,
                                    addedAt = obj.optLong("addedAt", System.currentTimeMillis())
                                )
                            )
                        }
                    }
                    if (memberList.isNotEmpty()) {
                        database.friendGroupDao().insertMembers(memberList)
                    }
                }

                // 4.5 Restore Expense Groups / Trips (before Transactions to satisfy foreign key)
                if (root.has("expense_groups")) {
                    val egArray = root.getJSONArray("expense_groups")
                    for (i in 0 until egArray.length()) {
                        val obj = egArray.getJSONObject(i)
                        val coverPath = resolveImagePath(obj.optString("coverImageUri").takeIf { it.isNotBlank() })
                        val linkedGId = obj.optLong("linkedFriendGroupId", -1L).takeIf { it > 0 }
                        val startD = if (obj.has("startDate") && !obj.isNull("startDate")) obj.getLong("startDate") else null
                        val endD = if (obj.has("endDate") && !obj.isNull("endDate")) obj.getLong("endDate") else null
                        val archAt = if (obj.has("archivedAt") && !obj.isNull("archivedAt")) obj.getLong("archivedAt") else null

                        val eg = ExpenseGroupEntity(
                            id = obj.optLong("id", 0L),
                            name = obj.getString("name"),
                            description = obj.optString("description").takeIf { it.isNotBlank() },
                            destination = obj.optString("destination").takeIf { it.isNotBlank() },
                            startDate = startD,
                            endDate = endD,
                            coverImageUri = coverPath,
                            iconName = obj.optString("iconName").takeIf { it.isNotBlank() },
                            colorHex = obj.optString("colorHex").takeIf { it.isNotBlank() },
                            linkedFriendGroupId = linkedGId,
                            groupType = obj.optString("groupType", "CUSTOM"),
                            currencyCode = obj.optString("currencyCode", "INR"),
                            simplifyDebts = obj.optBoolean("simplifyDebts", true),
                            isArchived = obj.optBoolean("isArchived", false),
                            archivedAt = archAt,
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                        database.expenseGroupDao().insertExpenseGroup(eg)
                    }
                }

                // 5. Restore Transactions & Participants
                if (root.has("transactions")) {
                    val txnArray = root.getJSONArray("transactions")
                    for (i in 0 until txnArray.length()) {
                        val obj = txnArray.getJSONObject(i)
                        val paidBy = obj.optLong("paidByFriendId", -1L).takeIf { it > 0 }
                        val gId = obj.optLong("groupId", -1L).takeIf { it > 0 }
                        val egId = obj.optLong("expenseGroupId", -1L).takeIf { it > 0 }
                        val egName = obj.optString("expenseGroupName").takeIf { it.isNotBlank() }
                        val billPath = resolveImagePath(obj.optString("billImagePath").takeIf { it.isNotBlank() })
                        val lat = if (obj.has("latitude") && !obj.isNull("latitude")) obj.getDouble("latitude") else null
                        val lon = if (obj.has("longitude") && !obj.isNull("longitude")) obj.getDouble("longitude") else null
                        val acc = if (obj.has("accuracyMeters") && !obj.isNull("accuracyMeters")) obj.getDouble("accuracyMeters").toFloat() else null
                        val locTime = if (obj.has("locationCapturedAt") && !obj.isNull("locationCapturedAt")) obj.getLong("locationCapturedAt") else null
                        val locSource = obj.optString("locationSource").takeIf { it.isNotBlank() }?.let {
                            runCatching { LocationSource.valueOf(it) }.getOrNull()
                        }
                        val locLabel = obj.optString("locationLabel").takeIf { it.isNotBlank() }
                        val mapsUrl = obj.optString("googleMapsUrl").takeIf { it.isNotBlank() }

                        val txnEntity = TransactionEntity(
                            id = obj.optLong("id", 0L),
                            title = obj.getString("title"),
                            description = obj.optString("description", ""),
                            amountPaise = obj.getLong("amountPaise"),
                            categoryId = obj.optLong("categoryId", 1L),
                            transactionDate = obj.getLong("transactionDate"),
                            paymentMethod = runCatching {
                                PaymentMethod.valueOf(obj.getString("paymentMethod"))
                            }.getOrDefault(PaymentMethod.UPI),
                            accountSource = obj.optString("accountSource").takeIf { it.isNotBlank() },
                            paidByFriendId = paidBy,
                            splitMethod = runCatching {
                                SplitMethod.valueOf(obj.getString("splitMethod"))
                            }.getOrDefault(SplitMethod.EQUAL),
                            transactionType = runCatching {
                                TransactionType.valueOf(obj.getString("transactionType"))
                            }.getOrDefault(TransactionType.EXPENSE),
                            transactionStatus = runCatching {
                                TransactionStatus.valueOf(obj.getString("transactionStatus"))
                            }.getOrDefault(TransactionStatus.ACTIVE),
                            source = runCatching {
                                TransactionSource.valueOf(obj.getString("source"))
                            }.getOrDefault(TransactionSource.MANUAL),
                            merchantName = obj.optString("merchantName").takeIf { it.isNotBlank() },
                            merchantNormalized = obj.optString("merchantNormalized").takeIf { it.isNotBlank() } ?: obj.optString("merchantName").takeIf { it.isNotBlank() }?.let { MerchantNormalizer.normalize(it).takeIf { n -> n.isNotBlank() } },
                            rawMerchant = obj.optString("rawMerchant").takeIf { it.isNotBlank() } ?: obj.optString("merchantName").takeIf { it.isNotBlank() },
                            sourcePackage = obj.optString("sourcePackage").takeIf { it.isNotBlank() },
                            referenceNumber = obj.optString("referenceNumber").takeIf { it.isNotBlank() },
                            upiReferenceNumber = obj.optString("upiReferenceNumber").takeIf { it.isNotBlank() } ?: obj.optString("referenceNumber").takeIf { it.isNotBlank() },
                            groupId = gId,
                            expenseGroupId = egId,
                            expenseGroupName = egName,
                            billImagePath = billPath,
                            latitude = lat,
                            longitude = lon,
                            accuracyMeters = acc,
                            locationCapturedAt = locTime,
                            locationSource = locSource,
                            locationLabel = locLabel,
                            googleMapsUrl = mapsUrl,
                            isSpread = obj.optBoolean("isSpread", false),
                            spreadDurationDays = obj.optInt("spreadDurationDays", 1),
                            spreadStartDate = if (obj.has("spreadStartDate") && !obj.isNull("spreadStartDate")) obj.getLong("spreadStartDate") else null,
                            spreadEndDate = if (obj.has("spreadEndDate") && !obj.isNull("spreadEndDate")) obj.getLong("spreadEndDate") else null,
                            internalTransactionId = obj.optString("internalTransactionId").takeIf { it.isNotBlank() },
                            reconciliationSource = obj.optString("reconciliationSource").takeIf { it.isNotBlank() },
                            reconciledAt = if (obj.has("reconciledAt") && !obj.isNull("reconciledAt")) obj.getLong("reconciledAt") else null,
                            bankConfirmationArrived = obj.optBoolean("bankConfirmationArrived", false),
                            upiFailureReason = obj.optString("upiFailureReason").takeIf { it.isNotBlank() },
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )

                        val participants = mutableListOf<TransactionParticipantEntity>()
                        if (obj.has("participants")) {
                            val pArray = obj.getJSONArray("participants")
                            for (j in 0 until pArray.length()) {
                                val pObj = pArray.getJSONObject(j)
                                val fId = pObj.optLong("friendId", -1L).takeIf { it > 0 }
                                participants.add(
                                    TransactionParticipantEntity(
                                        id = pObj.optLong("id", 0L),
                                        transactionId = txnEntity.id,
                                        friendId = fId,
                                        shareAmountPaise = pObj.getLong("shareAmountPaise"),
                                        percentage = pObj.optDouble("percentage", 0.0),
                                        splitMethod = runCatching {
                                            SplitMethod.valueOf(pObj.getString("splitMethod"))
                                        }.getOrDefault(SplitMethod.EQUAL)
                                    )
                                )
                            }
                        }

                        val allocations = mutableListOf<ExpenseAllocationEntity>()
                        if (obj.has("allocations")) {
                            val aArray = obj.getJSONArray("allocations")
                            for (j in 0 until aArray.length()) {
                                val aObj = aArray.getJSONObject(j)
                                allocations.add(
                                    ExpenseAllocationEntity(
                                        id = aObj.optLong("id", 0L),
                                        transactionId = txnEntity.id,
                                        allocationDate = aObj.getLong("allocationDate"),
                                        amountPaise = aObj.getLong("amountPaise"),
                                        createdAt = aObj.optLong("createdAt", System.currentTimeMillis()),
                                        updatedAt = aObj.optLong("updatedAt", System.currentTimeMillis())
                                    )
                                )
                            }
                        } else if (txnEntity.isSpread && txnEntity.spreadDurationDays > 1) {
                            val start = txnEntity.spreadStartDate ?: txnEntity.transactionDate
                            val calculated = ExpenseAllocationCalculator.calculateAllocations(
                                amountPaise = txnEntity.amountPaise,
                                durationDays = txnEntity.spreadDurationDays,
                                startDateMillis = start
                            )
                            allocations.addAll(calculated.map {
                                ExpenseAllocationEntity(
                                    id = 0L,
                                    transactionId = txnEntity.id,
                                    allocationDate = it.allocationDate,
                                    amountPaise = it.amountPaise,
                                    createdAt = System.currentTimeMillis(),
                                    updatedAt = System.currentTimeMillis()
                                )
                            })
                        }

                        database.transactionDao().saveTransactionWithParticipantsAndAllocations(txnEntity, participants, allocations)
                    }
                }

                // 6. Restore Settlements
                if (root.has("settlements")) {
                    val setArray = root.getJSONArray("settlements")
                    for (i in 0 until setArray.length()) {
                        val obj = setArray.getJSONObject(i)
                        val payerId = obj.optLong("payerId", -1L).takeIf { it > 0 }
                        val receiverId = obj.optLong("receiverId", -1L).takeIf { it > 0 }
                        val gId = if (obj.has("groupId") && !obj.isNull("groupId")) obj.getLong("groupId").takeIf { it > 0 } else null
                        val proofPath = resolveImagePath(obj.optString("proofImagePath").takeIf { it.isNotBlank() })
                        val settlement = SettlementEntity(
                            id = obj.optLong("id", 0L),
                            payerId = payerId,
                            receiverId = receiverId,
                            amountPaise = obj.getLong("amountPaise"),
                            settlementDate = obj.getLong("settlementDate"),
                            paymentMethod = runCatching {
                                PaymentMethod.valueOf(obj.getString("paymentMethod"))
                            }.getOrDefault(PaymentMethod.UPI),
                            referenceNumber = obj.optString("referenceNumber").takeIf { it.isNotBlank() },
                            notes = obj.optString("notes").takeIf { it.isNotBlank() },
                            groupId = gId,
                            proofImagePath = proofPath,
                            isReversed = obj.optBoolean("isReversed", false),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            upiPaymentStatus = runCatching {
                                SettlementPaymentStatus.valueOf(obj.getString("upiPaymentStatus"))
                            }.getOrDefault(SettlementPaymentStatus.SUCCESS),
                            upiVerificationStatus = runCatching {
                                SettlementVerificationStatus.valueOf(obj.getString("upiVerificationStatus"))
                            }.getOrDefault(SettlementVerificationStatus.MANUAL_UNVERIFIED),
                            upiTransactionRef = obj.optString("upiTransactionRef").takeIf { it.isNotBlank() },
                            upiResponseRaw = obj.optString("upiResponseRaw").takeIf { it.isNotBlank() },
                            upiPayerVpa = obj.optString("upiPayerVpa").takeIf { it.isNotBlank() },
                            upiReceiverVpa = obj.optString("upiReceiverVpa").takeIf { it.isNotBlank() }
                        )
                        database.settlementDao().insertSettlement(settlement)
                    }
                }

                // 6.5 Restore Group Activities
                if (root.has("group_activities")) {
                    val actArray = root.getJSONArray("group_activities")
                    for (i in 0 until actArray.length()) {
                        val obj = actArray.getJSONObject(i)
                        val actEntity = GroupActivityEntity(
                            id = obj.optLong("id", 0L),
                            groupId = obj.getLong("groupId"),
                            activityType = obj.getString("activityType"),
                            actorName = obj.optString("actorName", "User"),
                            description = obj.getString("description"),
                            amountPaise = if (obj.has("amountPaise") && !obj.isNull("amountPaise")) obj.getLong("amountPaise") else null,
                            targetId = if (obj.has("targetId") && !obj.isNull("targetId")) obj.getLong("targetId") else null,
                            timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                        )
                        database.groupActivityDao().insertActivity(actEntity)
                    }
                }

                // 7. Restore Input Usage (Smart Rankings)
                if (root.has("input_usage")) {
                    val usageArray = root.getJSONArray("input_usage")
                    for (i in 0 until usageArray.length()) {
                        val obj = usageArray.getJSONObject(i)
                        val usageEntity = InputUsageEntity(
                            id = obj.optLong("id", 0L),
                            fieldType = obj.getString("fieldType"),
                            optionId = obj.getString("optionId"),
                            usageCount = obj.optLong("usageCount", 1L),
                            lastUsedAt = obj.optLong("lastUsedAt", System.currentTimeMillis()),
                            preferenceScore = obj.optDouble("preferenceScore", 0.0)
                        )
                        database.inputUsageDao().insertOrUpdate(usageEntity)
                    }
                }

                // 8. Restore Pending Transactions
                if (root.has("pending_transactions")) {
                    val pendingArray = root.getJSONArray("pending_transactions")
                    for (i in 0 until pendingArray.length()) {
                        val obj = pendingArray.getJSONObject(i)
                        val lat = if (obj.has("latitude") && !obj.isNull("latitude")) obj.getDouble("latitude") else null
                        val lon = if (obj.has("longitude") && !obj.isNull("longitude")) obj.getDouble("longitude") else null
                        val acc = if (obj.has("accuracyMeters") && !obj.isNull("accuracyMeters")) obj.getDouble("accuracyMeters").toFloat() else null
                        val locTime = if (obj.has("locationCapturedAt") && !obj.isNull("locationCapturedAt")) obj.getLong("locationCapturedAt") else null
                        val locSource = obj.optString("locationSource").takeIf { it.isNotBlank() }?.let {
                            runCatching { LocationSource.valueOf(it) }.getOrNull()
                        }
                        val locLabel = obj.optString("locationLabel").takeIf { it.isNotBlank() }
                        val mapsUrl = obj.optString("googleMapsUrl").takeIf { it.isNotBlank() }

                        val pendingEntity = PendingTransactionEntity(
                            id = obj.optLong("id", 0L),
                            detectedAmountPaise = obj.getLong("detectedAmountPaise"),
                            detectedType = runCatching {
                                TransactionType.valueOf(obj.getString("detectedType"))
                            }.getOrDefault(TransactionType.EXPENSE),
                            detectedBank = obj.optString("detectedBank").takeIf { it.isNotBlank() },
                            detectedAccount = obj.optString("detectedAccount").takeIf { it.isNotBlank() },
                            detectedMerchant = obj.optString("detectedMerchant").takeIf { it.isNotBlank() },
                            rawMerchant = obj.optString("rawMerchant").takeIf { it.isNotBlank() } ?: obj.optString("detectedMerchant").takeIf { it.isNotBlank() },
                            merchantNormalized = obj.optString("merchantNormalized").takeIf { it.isNotBlank() } ?: obj.optString("detectedMerchant").takeIf { it.isNotBlank() }?.let { MerchantNormalizer.normalize(it).takeIf { n -> n.isNotBlank() } },
                            detectedTitle = obj.optString("detectedTitle").takeIf { it.isNotBlank() },
                            sourcePackage = obj.optString("sourcePackage").takeIf { it.isNotBlank() },
                            referenceNumber = obj.optString("referenceNumber").takeIf { it.isNotBlank() },
                            upiReferenceNumber = obj.optString("upiReferenceNumber").takeIf { it.isNotBlank() } ?: obj.optString("referenceNumber").takeIf { it.isNotBlank() },
                            rawContent = obj.getString("rawContent"),
                            timestamp = obj.getLong("timestamp"),
                            status = runCatching {
                                PendingStatus.valueOf(obj.getString("status"))
                            }.getOrDefault(PendingStatus.PENDING),
                            source = runCatching {
                                TransactionSource.valueOf(obj.getString("source"))
                            }.getOrDefault(TransactionSource.SMS),
                            latitude = lat,
                            longitude = lon,
                            accuracyMeters = acc,
                            locationCapturedAt = locTime,
                            locationSource = locSource,
                            locationLabel = locLabel,
                            googleMapsUrl = mapsUrl
                        )
                        database.pendingTransactionDao().insert(pendingEntity)
                    }
                }

                // 9. Restore Savings Goals
                if (root.has("savings_goals")) {
                    val goalArray = root.getJSONArray("savings_goals")
                    for (i in 0 until goalArray.length()) {
                        val obj = goalArray.getJSONObject(i)
                        val imagePath = resolveImagePath(obj.optString("imageUri").takeIf { it.isNotBlank() })
                        val targetD = if (obj.has("targetDate") && !obj.isNull("targetDate")) obj.getLong("targetDate") else null
                        val goalEntity = SavingsGoalEntity(
                            id = obj.optLong("id", 0L),
                            name = obj.getString("name"),
                            description = obj.optString("description").takeIf { it.isNotBlank() },
                            targetAmountPaise = obj.getLong("targetAmountPaise"),
                            targetDate = targetD,
                            category = runCatching { SavingsGoalCategory.valueOf(obj.getString("category")) }.getOrDefault(SavingsGoalCategory.CUSTOM),
                            imageUri = imagePath,
                            colorHex = obj.optString("colorHex", "#FFAD91"),
                            priority = runCatching { SavingsGoalPriority.valueOf(obj.getString("priority")) }.getOrDefault(SavingsGoalPriority.MEDIUM),
                            status = runCatching { SavingsGoalStatus.valueOf(obj.getString("status")) }.getOrDefault(SavingsGoalStatus.ACTIVE),
                            currentSavedPaise = obj.optLong("currentSavedPaise", 0L),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                        database.savingsGoalDao().insertGoal(goalEntity)
                    }
                }

                // 10. Restore Savings Entries
                if (root.has("savings_entries")) {
                    val entryArray = root.getJSONArray("savings_entries")
                    for (i in 0 until entryArray.length()) {
                        val obj = entryArray.getJSONObject(i)
                        val entryEntity = SavingsEntryEntity(
                            id = obj.optLong("id", 0L),
                            goalId = obj.getLong("goalId"),
                            amountPaise = obj.getLong("amountPaise"),
                            entryType = runCatching { SavingsEntryType.valueOf(obj.getString("entryType")) }.getOrDefault(SavingsEntryType.DEPOSIT),
                            entryDate = obj.getLong("entryDate"),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            description = obj.getString("description"),
                            paymentMethod = obj.optString("paymentMethod").takeIf { it.isNotBlank() },
                            note = obj.optString("note").takeIf { it.isNotBlank() }
                        )
                        database.savingsEntryDao().insertEntry(entryEntity)
                    }
                }
            }

              committed = true
            }

            true
        } catch (_: Exception) {
            // DB transaction failed or corrupted: rollback!
            false
        } finally {
            if (!committed) createdFiles.forEach { it.delete() }
            stagingDir?.deleteRecursively()
        }
    }

    suspend fun exportTransactionsToCsv(): String = withContext(Dispatchers.IO) {
        val txns = transactionRepository.getAllTransactionsList()
        val sb = StringBuilder()
        sb.append("ID,Date,Time,Title,Type,Category,Amount(INR),PaymentMethod,PaidBy,Status,Merchant,RefNo,UpiRefNo,Description\n")

        for (t in txns) {
            val dateStr = DateTimeUtils.formatDate(t.transactionDate, "yyyy-MM-dd")
            val timeStr = DateTimeUtils.formatTime(t.transactionDate)
            val amtStr = CurrencyUtils.formatPaiseToRupees(t.amountPaise, includeSymbol = false)
            val catStr = t.category?.name ?: "Other"
            val titleEscaped = "\"${t.title.replace("\"", "\"\"")}\""
            val descEscaped = "\"${t.description.replace("\"", "\"\"")}\""
            val merchantEscaped = "\"${(t.merchantName ?: "").replace("\"", "\"\"")}\""
            val upiRef = t.upiReferenceNumber ?: t.referenceNumber ?: ""

            sb.append("${t.id},$dateStr,$timeStr,$titleEscaped,${t.transactionType.name},$catStr,$amtStr,${t.paymentMethod.name},${t.paidByName},${t.transactionStatus.name},$merchantEscaped,${t.referenceNumber ?: ""},$upiRef,$descEscaped\n")
        }
        sb.toString()
    }

    suspend fun exportFriendsToCsv(): String = withContext(Dispatchers.IO) {
        val rawFriends = friendRepository.getAllFriendsList()
        val txns = transactionRepository.getAllTransactionsList()
        val sets = settlementRepository.getAllSettlementsList()
        val friendsWithLedger = LedgerCalculator.computeFriendLedgers(rawFriends, txns, sets)

        val sb = StringBuilder()
        sb.append("FriendID,Name,Phone,Email,TheyOweMe(INR),IOweThem(INR),NetBalance(INR),Status,Notes\n")

        for (f in friendsWithLedger) {
            val theyOweStr = CurrencyUtils.formatPaiseToRupees(f.totalTheyOweMePaise, includeSymbol = false)
            val iOweStr = CurrencyUtils.formatPaiseToRupees(f.totalIOweThemPaise, includeSymbol = false)
            val netStr = CurrencyUtils.formatPaiseToRupees(f.netBalancePaise, includeSymbol = false)
            val nameEscaped = "\"${f.name.replace("\"", "\"\"")}\""
            val notesEscaped = "\"${(f.notes ?: "").replace("\"", "\"\"")}\""

            sb.append("${f.id},$nameEscaped,${f.phoneNumber ?: ""},${f.email ?: ""},$theyOweStr,$iOweStr,$netStr,${f.status.name},$notesEscaped\n")
        }
        sb.toString()
    }

    suspend fun resetApp() = withContext(Dispatchers.IO) {
        database.withTransaction {
            database.clearAllTables()
            database.categoryDao().insertCategories(RupeeFlowDatabase.DEFAULT_CATEGORIES)
        }
    }
}
