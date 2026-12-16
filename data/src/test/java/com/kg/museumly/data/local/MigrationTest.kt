package com.kg.museumly.data.local

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.kg.museumly.data.di.DatabaseModule
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Create historical databases from the Room schemas without changing production migrations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun createDatabase(name: String, version: Int, fill: (SupportSQLiteDatabase) -> Unit) {
        val schema: JsonObject = Json.parseToJsonElement(
            File("schemas/com.kg.museumly.data.local.MuseumDatabase/$version.json").readText()
        ).jsonObject.getValue("database").jsonObject
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                    val table: String = entity.getValue("tableName").jsonPrimitive.content
                    fun sql(o: JsonObject): String =
                        o.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                    db.execSQL(sql(entity))
                    entity["indices"]?.jsonArray?.forEach { db.execSQL(sql(it.jsonObject)) }
                }
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build()
        )
        helper.use { fill(it.writableDatabase) }
    }

    @Test
    fun `9 to 10 keeps favorites and shared and drops the old feed rows`() {
        createDatabase("migration_test", 9) { db ->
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

            // Exercise 9 -> 10 directly, independent of the current Room version.
            MIGRATION_9_10.migrate(db)
            fun ids(query: String): List<String> = db.query(query).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }

            assertEquals(listOf("met:fav"), ids("SELECT artworkId FROM favorites"))
            assertEquals(listOf("cleveland:shared"), ids("SELECT artworkId FROM shared"))
            val kept = listOf("cleveland:shared", "met:fav")
            assertEquals(kept, ids("SELECT id FROM artworks ORDER BY id"))
            assertEquals(kept, ids("SELECT id FROM artwork_details ORDER BY id"))
            assertEquals(emptyList<String>(), ids("SELECT artworkId FROM placements"))
            assertEquals(emptyList<String>(), ids("SELECT name FROM sqlite_master WHERE name = 'provider_cursors'"))
        }
    }

    @Test
    fun `10 to 11 rebuilds the database with empty owner tables and no version`() = runTest {
        createDatabase("museum_db", 10) { db ->
            db.execSQL("INSERT INTO artworks (id, providerId, sectionId, title, imageUrl) VALUES ('met:1', 'met', 'asia', 't', 'u')")
            db.execSQL("INSERT INTO favorites VALUES ('met:1', 1)")
            db.execSQL("INSERT INTO shared VALUES ('met:1', 2)")
        }

        val database = DatabaseModule.provideDatabase(context)
        try {
            assertNull(database.artworkDao().byId("met:1"))
            assertEquals(0, database.favoritesDao().count(""))
            assertNull(database.sharesDao().row("", "met:1"))
            assertNull(database.favoritesAndSharesDao().version("alice"))
            database.openHelper.readableDatabase.query(
                "SELECT name FROM sqlite_master WHERE name = 'shared'"
            ).use { assertEquals(0, it.count) }
        } finally {
            database.close()
        }
    }
}
