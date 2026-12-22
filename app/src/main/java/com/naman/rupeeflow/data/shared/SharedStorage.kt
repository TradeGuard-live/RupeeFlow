package com.naman.rupeeflow.data.shared

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "shared_records", primaryKeys = ["ownerUid", "groupId", "kind", "recordId"])
data class SharedRecordEntity(val ownerUid: String, val groupId: String, val kind: String, val recordId: String,
    val json: String, val version: Long)

@Entity(tableName = "shared_outbox", indices = [Index(value = ["ownerUid", "groupId", "kind", "recordId"], unique = true)])
data class SharedOutboxEntity(@PrimaryKey val operationId: String, val ownerUid: String, val groupId: String,
    val kind: String, val recordId: String, val json: String, val baseVersion: Long,
    val status: String = "PENDING", val attempts: Int = 0, val nextAttemptAt: Long = 0, val error: String? = null)

@Entity(tableName = "shared_conflicts")
data class SharedConflictEntity(@PrimaryKey val operationId: String, val ownerUid: String, val groupId: String,
    val kind: String, val recordId: String, val localJson: String, val remoteJson: String, val remoteVersion: Long)

@Entity(tableName = "shared_id_mappings", primaryKeys = ["ownerUid", "localGroupId", "kind", "localId"])
data class SharedIdMappingEntity(val ownerUid: String, val localGroupId: Long, val kind: String, val localId: String, val remoteId: String)

@Entity(tableName = "shared_migrations", primaryKeys = ["ownerUid", "localGroupId"])
data class SharedMigrationEntity(val ownerUid: String, val localGroupId: Long, val groupId: String,
    val stage: String, val planJson: String, val expectedBalancesJson: String)

@Dao
interface SharedDao {
    @Query("SELECT * FROM shared_records WHERE ownerUid = :uid")
    fun observeRecords(uid: String): Flow<List<SharedRecordEntity>>
    @Query("SELECT * FROM shared_records WHERE ownerUid = :uid AND groupId = :gid")
    suspend fun records(uid: String, gid: String): List<SharedRecordEntity>
    @Upsert suspend fun cache(record: SharedRecordEntity)
    @Query("DELETE FROM shared_records WHERE ownerUid = :uid AND groupId = :gid")
    suspend fun evictGroup(uid: String, gid: String)
    @Query("SELECT * FROM shared_outbox WHERE ownerUid = :uid")
    fun observeOutbox(uid: String): Flow<List<SharedOutboxEntity>>
    @Query("SELECT * FROM shared_outbox WHERE ownerUid = :uid AND status IN ('PENDING', 'SYNCING') AND nextAttemptAt <= :now ORDER BY rowid")
    suspend fun due(uid: String, now: Long): List<SharedOutboxEntity>
    @Query("SELECT * FROM shared_outbox WHERE ownerUid = :uid AND groupId = :gid AND kind = :kind AND recordId = :id")
    suspend fun pending(uid: String, gid: String, kind: String, id: String): SharedOutboxEntity?
    @Insert suspend fun enqueue(operation: SharedOutboxEntity)
    @Update suspend fun update(operation: SharedOutboxEntity)
    @Query("DELETE FROM shared_outbox WHERE operationId = :op AND ownerUid = :uid")
    suspend fun acknowledge(uid: String, op: String)
    @Upsert suspend fun conflict(conflict: SharedConflictEntity)
    @Query("SELECT * FROM shared_conflicts WHERE ownerUid = :uid")
    fun observeConflicts(uid: String): Flow<List<SharedConflictEntity>>
    @Query("DELETE FROM shared_conflicts WHERE operationId = :op AND ownerUid = :uid")
    suspend fun clearConflict(uid: String, op: String)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun mapIdentity(mapping: SharedIdMappingEntity)
    @Query("SELECT * FROM shared_id_mappings WHERE ownerUid = :uid AND localGroupId = :localGroupId")
    suspend fun mappings(uid: String, localGroupId: Long): List<SharedIdMappingEntity>
    @Upsert suspend fun migration(migration: SharedMigrationEntity)
    @Query("SELECT * FROM shared_migrations WHERE ownerUid = :uid AND localGroupId = :localGroupId")
    suspend fun migration(uid: String, localGroupId: Long): SharedMigrationEntity?
}

val SHARED_MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE expense_groups ADD COLUMN syncMode TEXT NOT NULL DEFAULT 'OFFLINE'")
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_records (ownerUid TEXT NOT NULL, groupId TEXT NOT NULL, kind TEXT NOT NULL, recordId TEXT NOT NULL, json TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY(ownerUid, groupId, kind, recordId))")
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_outbox (operationId TEXT NOT NULL PRIMARY KEY, ownerUid TEXT NOT NULL, groupId TEXT NOT NULL, kind TEXT NOT NULL, recordId TEXT NOT NULL, json TEXT NOT NULL, baseVersion INTEGER NOT NULL, status TEXT NOT NULL, attempts INTEGER NOT NULL, nextAttemptAt INTEGER NOT NULL, error TEXT)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_shared_outbox_ownerUid_groupId_kind_recordId ON shared_outbox(ownerUid, groupId, kind, recordId)")
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_conflicts (operationId TEXT NOT NULL PRIMARY KEY, ownerUid TEXT NOT NULL, groupId TEXT NOT NULL, kind TEXT NOT NULL, recordId TEXT NOT NULL, localJson TEXT NOT NULL, remoteJson TEXT NOT NULL, remoteVersion INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_id_mappings (ownerUid TEXT NOT NULL, localGroupId INTEGER NOT NULL, kind TEXT NOT NULL, localId TEXT NOT NULL, remoteId TEXT NOT NULL, PRIMARY KEY(ownerUid, localGroupId, kind, localId))")
        db.execSQL("CREATE TABLE IF NOT EXISTS shared_migrations (ownerUid TEXT NOT NULL, localGroupId INTEGER NOT NULL, groupId TEXT NOT NULL, stage TEXT NOT NULL, planJson TEXT NOT NULL, expectedBalancesJson TEXT NOT NULL, PRIMARY KEY(ownerUid, localGroupId))")
        installSharedSourceGuards(db)
    }
}

/** Verified source snapshots remain in local reports/backups but cannot fork the shared ledger.
 * Database triggers cover every writer, including background ingestion and legacy screens.
 */
fun installSharedSourceGuards(db: SupportSQLiteDatabase) {
    val direct = mapOf("transactions" to "expenseGroupId", "settlements" to "groupId", "group_activities" to "groupId")
    for ((table, column) in direct) {
        for (action in listOf("INSERT", "UPDATE", "DELETE")) {
            val references = when(action) {
                "INSERT" -> "NEW.$column"
                "DELETE" -> "OLD.$column"
                else -> "NEW.$column, OLD.$column"
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS shared_guard_${table}_${action.lowercase()}
                BEFORE $action ON $table WHEN EXISTS(SELECT 1 FROM expense_groups WHERE syncMode='SHARED' AND id IN ($references))
                BEGIN SELECT RAISE(ABORT, 'This group is shared. Edit it from Shared groups.'); END""")
        }
    }
    for(table in listOf("transaction_participants", "transaction_items", "transaction_item_allocations", "expense_allocations")) {
        for(action in listOf("INSERT", "UPDATE", "DELETE")) {
            val references = when(action) { "INSERT" -> "NEW.transactionId"; "DELETE" -> "OLD.transactionId"; else -> "NEW.transactionId, OLD.transactionId" }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS shared_guard_${table}_${action.lowercase()}
                BEFORE $action ON $table WHEN EXISTS(SELECT 1 FROM transactions t JOIN expense_groups g ON g.id=t.expenseGroupId WHERE g.syncMode='SHARED' AND t.id IN ($references))
                BEGIN SELECT RAISE(ABORT, 'This group is shared. Edit it from Shared groups.'); END""")
        }
    }
    db.execSQL("""CREATE TRIGGER IF NOT EXISTS shared_guard_group_delete BEFORE DELETE ON expense_groups
        WHEN OLD.syncMode='SHARED' BEGIN SELECT RAISE(ABORT, 'Keep the verified local migration snapshot.'); END""")
}
