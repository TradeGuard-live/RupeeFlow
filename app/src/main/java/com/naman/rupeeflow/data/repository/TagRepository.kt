package com.naman.rupeeflow.data.repository

import androidx.room.withTransaction
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.local.dao.TagDao
import com.naman.rupeeflow.data.local.dao.TransactionDao
import com.naman.rupeeflow.data.local.entity.TagEntity
import com.naman.rupeeflow.data.local.entity.TransactionTagEntity
import com.naman.rupeeflow.domain.model.Tag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale

interface TagRepository {
    fun getAllTags(): Flow<List<Tag>>
    suspend fun getAllTagsList(): List<Tag>
    suspend fun getTagById(id: Long): Tag?
    suspend fun createTag(name: String, colorHex: String = "#6366F1"): Tag
    suspend fun updateTag(tagId: Long, newName: String, newColorHex: String): Tag
    suspend fun deleteTag(tagId: Long)
    suspend fun assignPrimaryTagToTransaction(transactionId: Long, tagId: Long?)
    suspend fun assignTagsToTransaction(transactionId: Long, tagIds: List<Long>)
    suspend fun ensureDefaultTags()
}

class TagRepositoryImpl(
    private val tagDao: TagDao,
    private val transactionDao: TransactionDao,
    private val database: RupeeFlowDatabase? = null
) : TagRepository {

    override fun getAllTags(): Flow<List<Tag>> {
        return tagDao.getAllTags().map { list -> list.map { it.toDomain() } }
    }

    override suspend fun getAllTagsList(): List<Tag> {
        return tagDao.getAllTagsList().map { it.toDomain() }
    }

    override suspend fun getTagById(id: Long): Tag? {
        return tagDao.getTagById(id)?.toDomain()
    }

    override suspend fun createTag(name: String, colorHex: String): Tag {
        val cleanName = name.trim().replace(Regex("\\s+"), " ")
        require(cleanName.isNotBlank()) { "Tag name cannot be empty" }
        val normalized = normalizeTagName(cleanName)
        val existing = tagDao.getTagByNormalizedName(normalized)
        require(existing == null) { "A tag named '${existing?.name}' already exists" }

        val now = System.currentTimeMillis()
        val entity = TagEntity(
            name = cleanName,
            normalizedName = normalized,
            colorHex = normalizeColorHex(colorHex),
            isDefault = false,
            createdAt = now,
            updatedAt = now
        )
        val id = tagDao.insertTag(entity)
        return entity.copy(id = id).toDomain()
    }

    override suspend fun updateTag(tagId: Long, newName: String, newColorHex: String): Tag {
        val existing = tagDao.getTagById(tagId)
            ?: throw IllegalArgumentException("Tag #$tagId not found")
        val cleanName = newName.trim().replace(Regex("\\s+"), " ")
        require(cleanName.isNotBlank()) { "Tag name cannot be empty" }
        val normalized = normalizeTagName(cleanName)
        val duplicate = tagDao.getTagByNormalizedName(normalized)
        require(duplicate == null || duplicate.id == tagId) {
            "A tag named '${duplicate?.name}' already exists"
        }

        val updated = existing.copy(
            name = cleanName,
            normalizedName = normalized,
            colorHex = normalizeColorHex(newColorHex),
            updatedAt = System.currentTimeMillis()
        )
        tagDao.updateTag(updated)
        return updated.toDomain()
    }

    override suspend fun deleteTag(tagId: Long) {
        val existing = tagDao.getTagById(tagId) ?: return
        val block: suspend () -> Unit = {
            transactionDao.clearTagFromTransactions(tagId)
            tagDao.deleteTag(existing)
        }
        if (database != null) {
            database.withTransaction { block() }
        } else {
            block()
        }
    }

    override suspend fun assignPrimaryTagToTransaction(transactionId: Long, tagId: Long?) {
        assignTagsToTransaction(transactionId, listOfNotNull(tagId))
    }

    // ✅ Persists primary + secondary tags atomically via transactions.tagId + transaction_tags
    override suspend fun assignTagsToTransaction(transactionId: Long, tagIds: List<Long>) {
        val cleanIds = tagIds.distinct()
        val primaryTagId = cleanIds.firstOrNull()
        val now = System.currentTimeMillis()
        val block: suspend () -> Unit = {
            transactionDao.updateTransactionTag(transactionId, primaryTagId, now)
            tagDao.clearTransactionTags(transactionId)
            cleanIds.forEachIndexed { index, tagId ->
                tagDao.upsertTransactionTag(
                    TransactionTagEntity(
                        transactionId = transactionId,
                        tagId = tagId,
                        isPrimary = index == 0,
                        assignedAt = now
                    )
                )
            }
        }
        if (database != null) {
            database.withTransaction { block() }
        } else {
            block()
        }
    }

    override suspend fun ensureDefaultTags() {
        if (tagDao.getCount() == 0) {
            val now = System.currentTimeMillis()
            tagDao.insertDefaultTags(
                RupeeFlowDatabase.DEFAULT_TAGS.map {
                    it.copy(createdAt = now, updatedAt = now)
                }
            )
        }
    }

    companion object {
        fun normalizeTagName(raw: String): String =
            raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

        fun normalizeColorHex(raw: String): String {
            val trimmed = raw.trim()
            return if (Regex("^#[0-9a-fA-F]{6}$").matches(trimmed)) trimmed else "#6366F1"
        }
    }

    private fun TagEntity.toDomain() = Tag(
        id = id,
        name = name,
        normalizedName = normalizedName,
        colorHex = colorHex,
        isDefault = isDefault,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}
