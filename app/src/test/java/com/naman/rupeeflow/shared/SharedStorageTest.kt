package com.naman.rupeeflow.shared

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.naman.rupeeflow.data.local.RupeeFlowDatabase
import com.naman.rupeeflow.data.shared.*
import com.naman.rupeeflow.data.repository.DatabaseBackupCodec
import androidx.room.withTransaction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SharedStorageTest {
    @Test fun migrationValidatesAgainstRoomAndPreservesOfflineRows() = runTest {
        val context=RuntimeEnvironment.getApplication(); val name="shared-migration-test.db"
        context.deleteDatabase(name)
        val schema=JSONObject(File("schemas/com.naman.rupeeflow.data.local.RupeeFlowDatabase/20.json").readText()).getJSONObject("database")
        val helper=FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
            .callback(object:SupportSQLiteOpenHelper.Callback(20) {
                override fun onCreate(db:SupportSQLiteDatabase) {
                    val entities=schema.getJSONArray("entities")
                    for(i in 0 until entities.length()) {
                        val e=entities.getJSONObject(i);val table=e.getString("tableName")
                        db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}",table))
                        val indices=e.getJSONArray("indices")
                        for(j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}",table))
                    }
                    val queries=schema.getJSONArray("setupQueries")
                    for(i in 0 until queries.length()) db.execSQL(queries.getString(i))
                    db.execSQL("INSERT INTO expense_groups(id,name,groupType,currencyCode,simplifyDebts,isArchived,createdAt,updatedAt) VALUES(7,'Original trip','TRIP','INR',1,0,1,2)")
                    db.execSQL("INSERT INTO transaction_ingestion_keys(`key`,createdAt) VALUES('private-ingestion-key',123)")
                }
                override fun onUpgrade(db:SupportSQLiteDatabase,oldVersion:Int,newVersion:Int) {}
            }).build())
        helper.writableDatabase;helper.close()
        val migrated=Room.databaseBuilder(context,RupeeFlowDatabase::class.java,name).addMigrations(SHARED_MIGRATION_20_21).allowMainThreadQueries().build()
        try {
            assertEquals("Original trip",migrated.expenseGroupDao().getExpenseGroupById(7)!!.name)
            assertEquals("OFFLINE",migrated.expenseGroupDao().getExpenseGroupById(7)!!.syncMode)
            val source=migrated.expenseGroupDao().getExpenseGroupById(7)!!
            migrated.expenseGroupDao().updateExpenseGroup(source.copy(syncMode="SHARED"))
            assertTrue(migrated.expenseGroupDao().getAllExpenseGroupsList().isEmpty())
            val error=assertThrows(Exception::class.java) {
                migrated.openHelper.writableDatabase.execSQL("INSERT INTO group_activities(groupId,activityType,actorName,description,timestamp) VALUES(7,'EXPENSE_CREATED','Me','Unexpected edit',1)")
            }
            assertTrue(error.message.orEmpty().contains("This group is shared"))
            assertThrows(Exception::class.java) { migrated.openHelper.writableDatabase.execSQL("DELETE FROM expense_groups WHERE id=7") }
            assertEquals("Original trip",migrated.expenseGroupDao().getExpenseGroupById(7)!!.name)
            migrated.openHelper.writableDatabase.query("SELECT createdAt FROM transaction_ingestion_keys WHERE `key`='private-ingestion-key'").use { assertTrue(it.moveToFirst());assertEquals(123,it.getLong(0)) }
        } finally {migrated.close();context.deleteDatabase(name)}
    }
    @Test fun accountScopesOutboxAndMappingsSurviveReopen() = runTest {
        val context=RuntimeEnvironment.getApplication();val name="shared-storage-test.db";context.deleteDatabase(name)
        fun open()=Room.databaseBuilder(context,RupeeFlowDatabase::class.java,name).allowMainThreadQueries().build()
        var db=open()
        val op=SharedOutboxEntity("operation","a","group","expenses","expense","{}",3)
        db.sharedDao().enqueue(op)
        db.sharedDao().cache(SharedRecordEntity("a","group","expenses","expense","{}",3))
        db.sharedDao().mapIdentity(SharedIdMappingEntity("a",1,"member","SELF","stable"))
        db.sharedDao().mapIdentity(SharedIdMappingEntity("a",1,"member","SELF","replacement"))
        db.sharedDao().migration(SharedMigrationEntity("a",1,"group","UPLOADING","{}","{}"))
        db.close();db=open()
        try {
            assertEquals(1,db.sharedDao().due("a",1).size)
            assertTrue(db.sharedDao().due("b",1).isEmpty())
            assertTrue(db.sharedDao().observeRecords("b").first().isEmpty())
            assertEquals("stable",db.sharedDao().mappings("a",1).single().remoteId)
            assertEquals("UPLOADING",db.sharedDao().migration("a",1)!!.stage)
            assertNull(db.sharedDao().migration("b",1))
            var rejected=false
            try {db.sharedDao().enqueue(op.copy(operationId="duplicate"))} catch(_:Exception) {rejected=true}
            assertTrue(rejected)
            db.sharedDao().acknowledge("b","operation")
            assertEquals(1,db.sharedDao().due("a",1).size)
        } finally {db.close();context.deleteDatabase(name)}
    }
    @Test fun backupOfSharedSourceRestoresOfflineWithoutReusingCloudMigration() = runTest {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),RupeeFlowDatabase::class.java).allowMainThreadQueries().build()
        try {
            db.expenseGroupDao().insertExpenseGroup(com.naman.rupeeflow.data.local.entity.ExpenseGroupEntity(id=7,name="Source",syncMode="SHARED"))
            db.sharedDao().migration(SharedMigrationEntity("owner",7,"remote","VERIFIED","{}","{}"))
            db.sharedDao().mapIdentity(SharedIdMappingEntity("owner",7,"group","7","remote"))
            db.sharedDao().enqueue(SharedOutboxEntity("draft","owner","remote","expenses","expense","{}",0))
            val snapshot=DatabaseBackupCodec.export(db.openHelper.writableDatabase) { null }
            assertEquals("OFFLINE",snapshot.getJSONArray("expense_groups").getJSONObject(0).getString("syncMode"))
            db.withTransaction { DatabaseBackupCodec.restore(db.openHelper.writableDatabase,snapshot) { null } }
            assertEquals("OFFLINE",db.expenseGroupDao().getExpenseGroupById(7)!!.syncMode)
            assertNull(db.sharedDao().migration("owner",7))
            assertTrue(db.sharedDao().mappings("owner",7).isEmpty())
            assertEquals(1,db.sharedDao().due("owner",1).size)
        } finally {db.close()}
    }

}
