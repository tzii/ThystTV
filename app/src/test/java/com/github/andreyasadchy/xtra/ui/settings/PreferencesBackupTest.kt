package com.github.andreyasadchy.xtra.ui.settings

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import com.github.andreyasadchy.xtra.db.AppDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PreferencesBackupTest {
    private val backup = """
        <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
        <map>
            <string name="ui_language">de</string>
            <string name="empty"></string>
            <string name="escaped">a &amp; b &lt;c&gt;</string>
            <boolean name="live_notifications_enabled" value="true" />
            <int name="chat_limit" value="300" />
            <long name="last_check" value="1763800000000" />
            <float name="speed" value="1.25" />
            <set name="tabs">
                <string>following</string>
                <string>games</string>
            </set>
            <null name="nothing" />
        </map>
    """.trimIndent()

    private fun read(xml: String) = PreferencesBackup.read(xml.byteInputStream())

    private fun createValidSqliteDb(
        file: File,
        markerValue: String,
        userVersion: Int = AppDatabase.VERSION,
    ) {
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA user_version = $userVersion")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS videos (id INTEGER PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS recent_emotes (name TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS video_positions (id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS local_follows (id INTEGER PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS meta (id INTEGER PRIMARY KEY, val TEXT)")
            db.execSQL("DELETE FROM meta")
            db.execSQL("INSERT INTO meta (id, val) VALUES (1, ?)", arrayOf(markerValue))
        }
    }

    private fun createUnrelatedSqliteDb(file: File, userVersion: Int = 1) {
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA user_version = $userVersion")
            db.execSQL("CREATE TABLE IF NOT EXISTS unrelated_notes (id INTEGER PRIMARY KEY, body TEXT)")
            db.execSQL("INSERT INTO unrelated_notes (id, body) VALUES (1, 'not a ThystTV database')")
        }
    }

    private fun readSqliteMarker(file: File): String =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT val FROM meta WHERE id = 1", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
        }

    private class FileSlot(
        private val file: File,
        private val failOnOpen: (() -> IOException?)? = null,
        private val failMidWriteAfterBytes: Int? = null,
    ) : BackupFileSlot {
        var openCount = 0
        var deleted = false

        override fun openInput(): InputStream? = file.takeIf { it.exists() }?.inputStream()

        override fun openOutput(): OutputStream {
            openCount++
            failOnOpen?.invoke()?.let { throw it }
            val failAfter = failMidWriteAfterBytes
            if (failAfter != null && openCount == 1) {
                // Truncates target and throws mid-write to simulate storage failure during overwrite.
                val raw = file.outputStream()
                return object : OutputStream() {
                    private var written = 0
                    override fun write(b: Int) {
                        if (written >= failAfter) {
                            raw.close()
                            throw IOException("Injected mid-write failure")
                        }
                        raw.write(b)
                        written++
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        val allowed = (failAfter - written).coerceAtLeast(0)
                        if (allowed > 0) {
                            val toWrite = minOf(len, allowed)
                            raw.write(b, off, toWrite)
                            written += toWrite
                        }
                        if (len > allowed) {
                            raw.close()
                            throw IOException("Injected mid-write failure")
                        }
                    }

                    override fun close() = raw.close()
                }
            }
            return file.outputStream()
        }

        override fun deleteIfPossible() {
            deleted = true
            file.delete()
        }
    }

    @Test
    fun `reads every SharedPreferences value type`() {
        val values = read(backup)!!

        assertEquals("de", values["ui_language"])
        assertEquals("", values["empty"])
        assertEquals("a & b <c>", values["escaped"])
        assertEquals(true, values["live_notifications_enabled"])
        assertEquals(300, values["chat_limit"])
        assertEquals(1_763_800_000_000L, values["last_check"])
        assertEquals(1.25f, values["speed"])
        assertEquals(setOf("following", "games"), values["tabs"])
        assertFalse(values.containsKey("nothing"))
    }

    @Test
    fun `restored values survive the next settings change`() {
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("restore_test", Context.MODE_PRIVATE)
        preferences.edit().putString("ui_language", "en").putBoolean("stale", true).commit()

        assertTrue(PreferencesBackup.restore(preferences, read(backup)!!))
        preferences.edit().putBoolean("changed_after_restore", true).commit()

        assertEquals("de", preferences.getString("ui_language", null))
        assertEquals(300, preferences.getInt("chat_limit", 0))
        assertEquals(setOf("following", "games"), preferences.getStringSet("tabs", null))
        assertFalse(preferences.contains("stale"))
        assertTrue(preferences.getBoolean("changed_after_restore", false))
    }

    @Test
    fun `other files are not treated as a settings backup`() {
        assertNull(read("""<resources><string name="a">b</string></resources>"""))
        assertNull(read("not xml at all"))
        assertNull(read(""))
    }

    // Export & Restore fixtures

    private lateinit var folder: File
    private lateinit var stagingDir: File
    private lateinit var settingsFile: File
    private lateinit var databaseFile: File
    private lateinit var savedSettings: File
    private lateinit var savedDatabase: File

    @Before
    fun createFixtures() {
        folder = Files.createTempDirectory("backup-test").toFile()
        stagingDir = File(folder, "staging").apply { mkdirs() }
        settingsFile = File(folder, "settings.xml").apply { writeText(backup) }
        databaseFile = File(folder, "database").also { createValidSqliteDb(it, "new-db") }
        savedSettings = File(folder, "saved.xml").apply { writeText("previous settings") }
        savedDatabase = File(folder, "saved.db").also { createValidSqliteDb(it, "previous-db") }
    }

    @After
    fun deleteFolder() {
        folder.deleteRecursively()
    }

    private fun export(
        prefsSlot: BackupFileSlot = FileSlot(savedSettings),
        dbSlot: BackupFileSlot = FileSlot(savedDatabase),
    ) = PreferencesBackup.export(settingsFile, databaseFile, stagingDir, prefsSlot, dbSlot)

    private fun assertPreviousBackupKept() {
        assertThrows(IOException::class.java) { export() }
        assertEquals("previous settings", savedSettings.readText())
        assertEquals("previous-db", readSqliteMarker(savedDatabase))
        assertTrue("staging dir should have no leftover files", stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `an export replaces the previous backup with one that can be restored`() {
        export()

        assertEquals(read(backup), savedSettings.inputStream().use(PreferencesBackup::read))
        assertEquals("new-db", readSqliteMarker(savedDatabase))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `settings that cannot be read leave the previous backup alone`() {
        settingsFile.writeText(backup.dropLast(20))
        assertPreviousBackupKept()
        settingsFile.writeText("")
        assertPreviousBackupKept()
        settingsFile.delete()
        assertPreviousBackupKept()
    }

    @Test
    fun `a database that cannot be read or is truncated leaves both previous files alone`() {
        databaseFile.writeText("SQLite")
        assertPreviousBackupKept()
        // Valid 16-byte SQLite header but truncated/corrupt body must also be rejected!
        databaseFile.writeBytes("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(128))
        assertPreviousBackupKept()
        databaseFile.delete()
        assertPreviousBackupKept()
    }

    @Test
    fun `mid-write database failure rolls back both overwritten backup files cleanly`() {
        val prefsSlot = FileSlot(savedSettings)
        val failingDbSlot = FileSlot(savedDatabase, failMidWriteAfterBytes = 32)

        assertThrows(IOException::class.java) {
            export(prefsSlot = prefsSlot, dbSlot = failingDbSlot)
        }

        // Previous valid backup pair must remain completely intact (not mismatched or truncated).
        assertEquals("previous settings", savedSettings.readText())
        assertEquals("previous-db", readSqliteMarker(savedDatabase))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `failure after creating new preferences file deletes partial file when no prior backup existed`() {
        savedSettings.delete()
        savedDatabase.delete()
        val prefsSlot = FileSlot(savedSettings)
        val failingDbSlot = FileSlot(savedDatabase, failOnOpen = { IOException("disk full") })

        assertThrows(IOException::class.java) {
            export(prefsSlot = prefsSlot, dbSlot = failingDbSlot)
        }

        assertTrue(prefsSlot.deleted)
        assertFalse(savedSettings.exists())
        assertFalse(savedDatabase.exists())
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `SAF resolver finds existing backup files with opaque document-provider IDs`() {
        val treeUri = Uri.parse("content://com.example.opaque.provider/tree/root-opaque-id")
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, "root-opaque-id")
        val cursor = MatrixCursor(
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
        ).apply {
            addRow(arrayOf("opaque-doc-111", "com.tzii.thysttv_preferences.xml"))
            addRow(arrayOf("opaque-doc-222", "database"))
        }
        val resolver = mock<ContentResolver>()
        whenever(resolver.query(eq(childrenUri), any(), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(cursor)

        val resolved = SafBackupResolver.findChildDocumentUri(resolver, treeUri, "database")
        assertNotNull(resolved)
        assertEquals(
            DocumentsContract.buildDocumentUriUsingTree(treeUri, "opaque-doc-222"),
            resolved,
        )
    }

    @Test
    fun `stageRestore classifies opaque provider streams by content and rejects corrupted files before touching live data`() {
        val livePrefs = RuntimeEnvironment.getApplication().getSharedPreferences("live_restore_guard", Context.MODE_PRIVATE)
        livePrefs.edit().putString("ui_language", "en").commit()
        val liveDb = File(folder, "live_db").also { createValidSqliteDb(it, "live-original") }

        // Opaque URIs (no .xml extension!) containing valid XML and valid SQLite DB in arbitrary order
        val staged = PreferencesBackup.stageRestore(
            inputs = listOf(
                { databaseFile.inputStream() },
                { settingsFile.inputStream() },
            ),
            stagingDir = stagingDir,
        )
        try {
            assertEquals("de", staged.preferences?.get("ui_language"))
            assertNotNull(staged.databaseFile)
            assertEquals("new-db", readSqliteMarker(staged.databaseFile!!))
        } finally {
            staged.cleanup()
        }

        // Corrupted database (valid 16-byte header, corrupt body) paired with valid XML must fail completely
        val corruptDb = File(folder, "corrupt.db").apply {
            writeBytes("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(256) { 0x55 })
        }
        assertThrows(IOException::class.java) {
            PreferencesBackup.stageRestore(
                inputs = listOf({ settingsFile.inputStream() }, { corruptDb.inputStream() }),
                stagingDir = stagingDir,
            )
        }

        // Injected read failure on second stream must fail cleanly with zero staged leftovers
        assertThrows(IOException::class.java) {
            PreferencesBackup.stageRestore(
                inputs = listOf(
                    { settingsFile.inputStream() },
                    {
                        object : InputStream() {
                            override fun read(): Int = throw IOException("injected read failure")
                        }
                    },
                ),
                stagingDir = stagingDir,
            )
        }

        // Live state was never mutated.
        assertEquals("en", livePrefs.getString("ui_language", null))
        assertEquals("live-original", readSqliteMarker(liveDb))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `replaceDatabaseAtomically swaps cleanly and restores prior live database on swap or post-swap failure`() {
        val liveDir = File(folder, "live_db_dir").apply { mkdirs() }
        val liveDb = File(liveDir, "database").also { createValidSqliteDb(it, "live-v1") }
        val liveWal = File(liveDir, "database-wal").apply { writeText("wal-v1") }
        val liveShm = File(liveDir, "database-shm").apply { writeText("shm-v1") }
        val replacementDb = File(folder, "replacement.db").also { createValidSqliteDb(it, "restored-v2") }

        // 1. Injected mid-swap failure after truncating liveDb must roll back liveDb + wal + shm!
        assertThrows(IOException::class.java) {
            PreferencesBackup.replaceDatabaseAtomically(
                stagedDatabase = replacementDb,
                liveDatabase = liveDb,
                swapFile = { _, target ->
                    target.writeBytes(byteArrayOf(1, 2, 3)) // corrupts target before throwing
                    throw IOException("injected swap failure")
                },
            )
        }
        assertEquals("wal-v1", liveWal.readText())
        assertEquals("shm-v1", liveShm.readText())
        assertEquals("live-v1", readSqliteMarker(liveDb))

        // 2. Post-swap failure (e.g. SharedPreferences commit fails) must also roll back liveDb!
        liveWal.writeText("wal-v1")
        liveShm.writeText("shm-v1")
        assertThrows(IOException::class.java) {
            PreferencesBackup.replaceDatabaseAtomically(
                stagedDatabase = replacementDb,
                liveDatabase = liveDb,
                afterSwap = { throw IOException("prefs commit failed") },
            )
        }
        assertEquals("wal-v1", liveWal.readText())
        assertEquals("shm-v1", liveShm.readText())
        assertEquals("live-v1", readSqliteMarker(liveDb))

        // 3. Successful swap replaces liveDb cleanly and deletes stale WAL/SHM + temp files.
        liveWal.writeText("wal-v1")
        liveShm.writeText("shm-v1")
        val beforeSwapCalled = ByteArrayOutputStream()
        PreferencesBackup.replaceDatabaseAtomically(
            stagedDatabase = replacementDb,
            liveDatabase = liveDb,
            beforeSwap = { beforeSwapCalled.write(1) },
        )
        assertEquals(1, beforeSwapCalled.size())
        assertFalse(liveWal.exists())
        assertFalse(liveShm.exists())
        assertArrayEquals(arrayOf("database"), liveDir.list())
        assertEquals("restored-v2", readSqliteMarker(liveDb))
    }

    @Test
    fun `export aborts cleanly without writing either file when an existing SAF document cannot be read`() {
        val treeUri = Uri.parse("content://com.example.opaque.provider/tree/root-opaque-id")
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, "root-opaque-id")
        val prefsUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "opaque-doc-prefs")
        val dbUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, "opaque-doc-db")

        fun makeCursor() = MatrixCursor(
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
        ).apply {
            addRow(arrayOf("opaque-doc-prefs", "com.tzii.thysttv_preferences.xml"))
            addRow(arrayOf("opaque-doc-db", "database"))
        }

        // Case 1: openInputStream returns null for an existing SAF document.
        val resolverReturningNull = mock<ContentResolver>()
        whenever(resolverReturningNull.query(eq(childrenUri), any(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenAnswer { makeCursor() }
        whenever(resolverReturningNull.openInputStream(eq(prefsUri))).thenReturn(null)

        assertThrows(IOException::class.java) {
            PreferencesBackup.export(
                preferences = settingsFile,
                database = databaseFile,
                stagingDir = stagingDir,
                preferencesSlot = SafBackupSlot(resolverReturningNull, treeUri, "com.tzii.thysttv_preferences.xml", "text/xml"),
                databaseSlot = SafBackupSlot(resolverReturningNull, treeUri, "database", "application/octet-stream"),
            )
        }
        verify(resolverReturningNull, never()).openOutputStream(any(), any())
        verify(resolverReturningNull, never()).openOutputStream(any())
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())

        // Case 2: openInputStream throws SecurityException for an existing SAF document.
        val resolverThrowing = mock<ContentResolver>()
        whenever(resolverThrowing.query(eq(childrenUri), any(), anyOrNull(), anyOrNull(), anyOrNull()))
            .thenAnswer { makeCursor() }
        whenever(resolverThrowing.openInputStream(eq(prefsUri)))
            .thenAnswer { savedSettings.inputStream() }
        whenever(resolverThrowing.openInputStream(eq(dbUri)))
            .thenThrow(SecurityException("revoked read grant"))

        assertThrows(IOException::class.java) {
            PreferencesBackup.export(
                preferences = settingsFile,
                database = databaseFile,
                stagingDir = stagingDir,
                preferencesSlot = SafBackupSlot(resolverThrowing, treeUri, "com.tzii.thysttv_preferences.xml", "text/xml"),
                databaseSlot = SafBackupSlot(resolverThrowing, treeUri, "database", "application/octet-stream"),
            )
        }
        verify(resolverThrowing, never()).openOutputStream(any(), any())
        verify(resolverThrowing, never()).openOutputStream(any())
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `snapshotSlot closes input stream if temp file creation fails`() {
        val closed = AtomicBoolean(false)
        val slot = object : BackupFileSlot {
            override fun openInput(): InputStream = object : InputStream() {
                override fun read(): Int = -1
                override fun close() {
                    closed.set(true)
                }
            }
            override fun openOutput(): OutputStream = throw UnsupportedOperationException()
        }
        val missingDir = File(folder, "does-not-exist-dir")

        assertThrows(IOException::class.java) {
            PreferencesBackup.snapshotSlot(slot, missingDir, "backup-prev-")
        }
        assertTrue("Opened input stream must be closed when temp file creation fails", closed.get())
    }

    @Test
    fun `SQLite validation rejects unrelated databases and unsupported schema versions while accepting older ThystTV backups`() {
        val liveDb = File(folder, "live_db_schema_guard").also { createValidSqliteDb(it, "live-original") }

        // Unrelated SQLite DB that passes PRAGMA quick_check (with 0 ThystTV tables) must be rejected.
        val unrelatedDb = File(folder, "unrelated.db").also { createUnrelatedSqliteDb(it, userVersion = 1) }
        assertThrows(IOException::class.java) {
            PreferencesBackup.stageRestore(
                inputs = listOf({ settingsFile.inputStream() }, { unrelatedDb.inputStream() }),
                stagingDir = stagingDir,
            )
        }

        // Valid ThystTV tables with user_version == 0 or > AppDatabase.VERSION must be rejected.
        val versionZeroDb = File(folder, "version0.db").also { createValidSqliteDb(it, "v0", userVersion = 0) }
        assertThrows(IOException::class.java) {
            PreferencesBackup.validateDatabase(versionZeroDb)
        }
        val futureVersionDb = File(folder, "future.db").also {
            createValidSqliteDb(it, "future", userVersion = AppDatabase.VERSION + 1)
        }
        assertThrows(IOException::class.java) {
            PreferencesBackup.validateDatabase(futureVersionDb)
        }

        // Older valid ThystTV backup (e.g. schema v20 with core tables + room_master_table) is accepted.
        val olderBackupDb = File(folder, "older_v20.db").also { createValidSqliteDb(it, "older-v20", userVersion = 20) }
        val stagedOlder = PreferencesBackup.stageRestore(
            inputs = listOf({ olderBackupDb.inputStream() }),
            stagingDir = stagingDir,
        )
        try {
            assertNotNull(stagedOlder.databaseFile)
            assertEquals("older-v20", readSqliteMarker(stagedOlder.databaseFile!!))
        } finally {
            stagedOlder.cleanup()
        }

        assertEquals("live-original", readSqliteMarker(liveDb))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `failed rollback preserves recovery copies on disk for both restore and export`() {
        val liveDir = File(folder, "live_db_rollback_fail").apply { mkdirs() }
        val liveDb = File(liveDir, "database").also { createValidSqliteDb(it, "live-v1") }
        val liveWal = File(liveDir, "database-wal").apply { writeText("wal-v1") }
        val liveShm = File(liveDir, "database-shm").apply { writeText("shm-v1") }
        val replacementDb = File(folder, "replacement_fail.db").also { createValidSqliteDb(it, "restored-v2") }

        val thrown = assertThrows(IOException::class.java) {
            PreferencesBackup.replaceDatabaseAtomically(
                stagedDatabase = replacementDb,
                liveDatabase = liveDb,
                swapFile = { _, target ->
                    target.writeBytes(byteArrayOf(1, 2, 3))
                    throw IOException("injected swap failure")
                },
                rollbackFile = { _, _ ->
                    throw IOException("injected rollback failure")
                },
            )
        }
        assertTrue(thrown.suppressed.any { it.message == "injected rollback failure" })

        val prevDbBackup = File(liveDir, "database.rollback.bak")
        val prevWalBackup = File(liveDir, "database-wal.rollback.bak")
        val prevShmBackup = File(liveDir, "database-shm.rollback.bak")
        assertTrue("DB recovery copy must be preserved when rollback fails", prevDbBackup.exists())
        assertTrue("WAL recovery copy must be preserved when rollback fails", prevWalBackup.exists())
        assertTrue("SHM recovery copy must be preserved when rollback fails", prevShmBackup.exists())
        assertEquals("live-v1", readSqliteMarker(prevDbBackup))
        assertEquals("wal-v1", prevWalBackup.readText())
        assertEquals("shm-v1", prevShmBackup.readText())

        // Export rollback failure must also preserve the failed slot's snapshot copy.
        val exportStaging = File(folder, "export_rollback_staging").apply { mkdirs() }
        var prefsOpenCount = 0
        val prefsSlotFailingOnRollback = object : BackupFileSlot {
            override fun openInput(): InputStream = savedSettings.inputStream()
            override fun openOutput(): OutputStream {
                prefsOpenCount++
                if (prefsOpenCount == 2) throw IOException("injected export rollback failure")
                return savedSettings.outputStream()
            }
        }
        val failingDbSlot = FileSlot(savedDatabase, failMidWriteAfterBytes = 16)
        assertThrows(IOException::class.java) {
            PreferencesBackup.export(
                preferences = settingsFile,
                database = databaseFile,
                stagingDir = exportStaging,
                preferencesSlot = prefsSlotFailingOnRollback,
                databaseSlot = failingDbSlot,
            )
        }
        val remainingSnapshots = exportStaging.listFiles().orEmpty().filter { it.name.startsWith("backup-prev-prefs-") }
        assertEquals(
            "Prefs recovery snapshot must be preserved when export rollback fails",
            1,
            remainingSnapshots.size,
        )
        assertEquals("previous settings", remainingSnapshots.single().readText())
    }
}
