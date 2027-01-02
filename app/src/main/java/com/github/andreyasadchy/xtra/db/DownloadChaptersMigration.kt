package com.github.andreyasadchy.xtra.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Null means the chapters of a download aren't known, which is true of every download before this. */
internal val DOWNLOAD_CHAPTERS_MIGRATION = object : Migration(36, 37) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE videos ADD COLUMN chapters TEXT")
    }
}
