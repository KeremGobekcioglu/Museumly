package com.kg.museumly.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Builds a real version 9 file from the exported schema, then opens it with the migration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun createVersion9(name: String, fill: (SupportSQLiteDatabase) -> Unit) {
        val schema: JsonObject = Json.parseToJsonElement(
            File("schemas/com.kg.museumly.data.local.MuseumDatabase/9.json").readText()
        ).jsonObject.getValue("database").jsonObject
        val callback = object : SupportSQLiteOpenHelper.Callback(9) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                    val table: String = entity.getValue("tableName").jsonPrimitive.content
                    fun sql(o: JsonObject): String =
                        o.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                    db.execSQL(sql(entity))
                    entity["indices"]?.jsonArray?.forEach { db.execSQL(sql(it.jsonObject)) }
                }
                fill(db)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build()
        )
        helper.writableDatabase.close()
    }

    @Test
    fun `9 to 10 keeps favorites and shared and drops the old feed rows`() = runTest {
        createVersion9("migration_test") { db ->
            for (id in listOf("met:fav", "cleveland:shared", "met:feedOnly")) {
                db.execSQL(
                    "INSERT INTO artworks (id, providerId, sectionId, title, imageUrl) " +
                        "VALUES ('$id', 'met', 'asia', 't', 'u')"
                )
                db.execSQL("INSERT INTO artwork_details (id) VALUES ('$id')")
                db.execSQL("INSERT INTO placements (artworkId, position, listKey) VALUES ('$id', 0, 'asia')")
            }
            db.execSQL("INSERT INTO favorites (artworkId, favoritedAt) VALUES ('met:fav', 1)")
            db.execSQL("INSERT INTO shared (artworkId, sharedAt) VALUES ('cleveland:shared', 1)")
            db.execSQL("INSERT INTO provider_cursors (providerId, next) VALUES ('met:6', '3')")
        }

        // No destructive fallback here: a broken migration must fail the test.
        val database = Room.databaseBuilder(context, MuseumDatabase::class.java, "migration_test")
            .addMigrations(MIGRATION_9_10)
            .allowMainThreadQueries()
            .build()

        assertEquals(listOf("met:fav"), database.favoritesDao().getFavorites(null).first().map { it.id })
        assertEquals(listOf("cleveland:shared"), database.sharedDao().getShared(null).first().map { it.id })
        assertNotNull(database.artworkDetailDao().getById("met:fav"))
        assertNotNull(database.artworkDetailDao().getById("cleveland:shared"))
        assertNull(database.artworkDao().byId("met:feedOnly"))
        assertNull(database.artworkDetailDao().getById("met:feedOnly"))
        assertEquals(0, database.placementDao().count("asia"))
        database.close()
    }
}
