package com.kg.museumly.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 9 → 10: the feed moved to server positions, so old list rows are wrong.
 * Keeps favorites, shared, and the artworks and details they point to.
 */
val MIGRATION_9_10: Migration = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val kept = "SELECT artworkId FROM favorites UNION SELECT artworkId FROM shared"
        db.execSQL("DELETE FROM placements")
        db.execSQL("DELETE FROM artwork_details WHERE id NOT IN ($kept)")
        db.execSQL("DELETE FROM artworks WHERE id NOT IN ($kept)")
        db.execSQL("DROP TABLE provider_cursors")
    }
}
