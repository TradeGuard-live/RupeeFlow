package com.naman.rupeeflow.data.repository

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Offline-only snapshot; shared account state is deliberately excluded. Identifiers come from this allowlist / SQLite, never the backup. */
internal object DatabaseBackupCodec {
    const val FORMAT = "room-tables-v1"
    // Parents precede children. Only offline tables, including ingestion tombstones.
    val tables = listOf("categories", "friends", "friend_groups", "friend_group_members",
        "expense_groups", "tags", "transactions", "transaction_participants", "expense_allocations",
        "transaction_items", "transaction_item_allocations", "transaction_tags", "settlements",
        "pending_transactions", "group_activities", "savings_goals", "savings_entries",
        "input_usage", "report_drafts", "transaction_ingestion_keys", "payment_requests")
    private val imageColumns = setOf("profileImagePath", "groupImagePath", "coverImageUri",
        "billImagePath", "proofImagePath", "imageUri")
    private val booleanColumns = setOf("isDefault", "isArchived", "simplifyDebts", "isSpread",
        "bankConfirmationArrived", "isPrimary", "isReversed")

    fun export(db: SupportSQLiteDatabase, embed: (String?) -> String?): JSONObject {
        val root = JSONObject().put("format", FORMAT).put("schemaVersion", db.version)
        for (table in tables) {
            val rows = JSONArray()
            db.query("SELECT * FROM `$table`").use { cursor ->
                while (cursor.moveToNext()) {
                    val row = JSONObject()
                    for (i in 0 until cursor.columnCount) {
                        val column = cursor.getColumnName(i)
                        val value: Any? = when {
                            cursor.isNull(i) -> JSONObject.NULL
                            column in imageColumns -> embed(cursor.getString(i)) ?: JSONObject.NULL
                            column in booleanColumns -> cursor.getLong(i) != 0L
                            else -> when (cursor.getType(i)) {
                                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                                Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                                Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
                                else -> error("Unsupported backup value type")
                            }
                        }
                        // A portable backup restores a standalone offline snapshot; never cloud access.
                        row.put(column, if (table == "expense_groups" && column == "syncMode") "OFFLINE" else value)
                    }
                    rows.put(row)
                }
            }
            root.put(table, rows)
        }
        // Keep the existing human-readable transaction representation and preview consumers.
        val participants = root.getJSONArray("transaction_participants").objects().groupBy { it.getLong("transactionId") }
        val allocations = root.getJSONArray("expense_allocations").objects().groupBy { it.getLong("transactionId") }
        for (row in root.getJSONArray("transactions").objects()) {
            row.put("participants", JSONArray(participants[row.getLong("id")].orEmpty()))
            row.put("allocations", JSONArray(allocations[row.getLong("id")].orEmpty()))
        }
        return root
    }

    fun restore(db: SupportSQLiteDatabase, root: JSONObject, resolve: (String?) -> String?) {
        BackupDomainValidation.validate(root)
        if (root.getInt("schemaVersion") == 20 && db.version == 21) {
            for (group in root.getJSONArray("expense_groups").objects()) group.put("syncMode", "OFFLINE")
            root.put("schemaVersion", 21)
        }
        require(root.getInt("schemaVersion") == db.version) { "Unsupported database snapshot schema" }
        // Reject incomplete snapshots rather than silently dropping a newer feature's data.
        for (table in tables) require(root.optJSONArray(table) != null) { "Missing backup table: $table" }

        for (group in root.getJSONArray("expense_groups").objects()) {
            db.execSQL("UPDATE expense_groups SET syncMode='OFFLINE' WHERE id=?", arrayOf(group.getLong("id")))
            // Restoring a standalone offline source must not reuse an old VERIFIED cloud plan.
            // Remote records and pending cloud drafts remain intact and account-scoped.
            db.execSQL("DELETE FROM shared_migrations WHERE localGroupId=?", arrayOf(group.getLong("id")))
            db.execSQL("DELETE FROM shared_id_mappings WHERE localGroupId=?", arrayOf(group.getLong("id")))
        }
        // Replace only collections owned by imported transactions, leaving unrelated records intact.
        val transactionIds = root.getJSONArray("transactions").objects().map { it.getLong("id") }
        val childTables = listOf("transaction_item_allocations", "transaction_items", "transaction_tags",
            "transaction_participants", "expense_allocations")
        for (id in transactionIds) for (table in childTables) {
            db.delete(table, "transactionId = ?", arrayOf(id))
        }
        for (table in tables) {
            val columns = mutableListOf<Column>()
            db.query("PRAGMA table_info(`$table`)").use { c ->
                while (c.moveToNext()) columns += Column(c.getString(1), c.getString(2), c.getInt(3) != 0, c.getInt(5) > 0)
            }
            val keys = columns.filter { it.primaryKey }
            require(keys.isNotEmpty())
            val seenKeys = mutableSetOf<List<Any>>()
            for (row in root.getJSONArray(table).objects()) {
                val permitted = columns.map { it.name }.toSet() + if (table == "transactions") setOf("participants", "allocations") else emptySet()
                require(row.keys().asSequence().all { it in permitted }) { "Unknown backup column" }
                val values = ContentValues()
                for (column in columns) {
                    require(row.has(column.name)) { "Missing backup column" }
                    val value = row.get(column.name)
                    if (table == "expense_groups" && column.name == "syncMode") require(value == "OFFLINE") { "Cloud group state is not portable" }
                    if (value === JSONObject.NULL) {
                        require(!column.notNull && !column.primaryKey) { "Required backup value missing" }
                        values.putNull(column.name)
                    } else if (column.name in imageColumns) {
                        val path = resolve(value as? String ?: error("Invalid attachment path"))
                        if (path == null) values.putNull(column.name) else values.put(column.name, path)
                    } else when (column.type) {
                        "INTEGER" -> {
                            val number = if (value is Boolean) { if (value) 1L else 0L }
                                else (value as? Number)?.toString()?.toLongOrNull() ?: error("Invalid integer")
                            if (column.name in booleanColumns) require(number == 0L || number == 1L) { "Invalid boolean" }
                            if (value is Boolean) require(column.name in booleanColumns) { "Boolean used as a number" }
                            if (column.primaryKey) require(number > 0L) { "Invalid record identity" }
                            if (column.name.endsWith("Paise")) require(number >= 0L) { "Negative monetary value" }
                            values.put(column.name, number)
                        }
                        "REAL" -> {
                            val number = (value as? Number)?.toDouble() ?: error("Invalid real value")
                            require(number.isFinite())
                            values.put(column.name, number)
                        }
                        "TEXT" -> values.put(column.name, value as? String ?: error("Invalid text value"))
                        else -> error("Unsupported backup column type")
                    }
                }
                val identity = keys.map { values.get(it.name) ?: error("Missing record identity") }
                require(seenKeys.add(identity)) { "Duplicate backup identity" }
                // UPDATE + INSERT avoids SQLite REPLACE deleting a parent and cascading its children.
                val where = keys.joinToString(" AND ") { "`${it.name}` = ?" }
                val args = identity.toTypedArray()
                if (db.update(table, SQLiteDatabase.CONFLICT_ABORT, values, where, args) == 0) {
                    db.insert(table, SQLiteDatabase.CONFLICT_ABORT, values)
                }
            }
        }
        db.query("PRAGMA foreign_key_check").use { require(!it.moveToFirst()) { "Broken backup relationships" } }
        db.query("""SELECT t.id FROM transactions t JOIN transaction_participants p ON p.transactionId=t.id
            GROUP BY t.id HAVING SUM(p.shareAmountPaise) != t.amountPaise""").use {
            require(!it.moveToFirst()) { "Participant amounts do not equal the transaction" }
        }
    }

    private data class Column(val name: String, val type: String, val notNull: Boolean, val primaryKey: Boolean)
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
}
