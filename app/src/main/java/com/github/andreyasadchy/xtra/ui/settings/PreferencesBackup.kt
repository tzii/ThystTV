package com.github.andreyasadchy.xtra.ui.settings

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Xml
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.andreyasadchy.xtra.db.AppDatabase
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * A readable/writable destination slot for one backup artifact (preferences XML or SQLite DB).
 *
 * Separating slot lookup from [PreferencesBackup.export] lets SAF providers with opaque document
 * IDs resolve and create children via [DocumentsContract] without string-building URIs, and lets
 * export snapshot existing contents before overwriting so mid-write failures can roll back.
 */
internal interface BackupFileSlot {
    /**
     * Opens the existing destination file for reading, or returns null only if it does not exist yet.
     * Throws [IOException] if an existing destination cannot be opened for reading.
     */
    fun openInput(): InputStream?

    /** Length from the original directory entry, if the provider reported it. */
    val originalSize: Long? get() = null

    /** Opens the destination file for writing, truncating any existing contents. */
    fun openOutput(): OutputStream

    /** Deletes a newly created destination file when rolling back an aborted export. */
    fun deleteIfPossible() {}
}

/**
 * Resolves and creates child documents inside a SAF tree URI without assuming path-based IDs
 * (works for both ExternalStorageProvider and opaque document-provider IDs).
 */
internal object SafBackupResolver {
    data class Document(val uri: Uri, val size: Long?)

    fun findChild(resolver: ContentResolver, treeUri: Uri, name: String): Document? {
        val parentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val listing = resolver.query(childrenUri, projection, null, null, null)
            ?: throw IOException("Couldn't list the backup folder")
        listing.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (idCol < 0 || nameCol < 0 || cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)
            ) {
                throw IOException("Incomplete backup folder listing")
            }
            val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            var found: Document? = null
            while (cursor.moveToNext()) {
                val displayName = cursor.getString(nameCol) ?: throw IOException("Missing document name")
                if (displayName != name) continue
                val docId = cursor.getString(idCol)
                if (docId.isNullOrBlank() || found != null) throw IOException("Ambiguous backup document: $name")
                val size = if (sizeCol < 0 || cursor.isNull(sizeCol)) null else cursor.getLong(sizeCol).takeIf { it >= 0L }
                found = Document(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId), size)
            }
            return found
        }
    }

    fun createChildDocumentUri(
        resolver: ContentResolver,
        treeUri: Uri,
        name: String,
        fallbackMimeType: String,
    ): Uri {
        val parentId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
        val created = try {
            DocumentsContract.createDocument(resolver, parentUri, "", name)
        } catch (_: IllegalArgumentException) {
            null
        } ?: try {
            DocumentsContract.createDocument(resolver, parentUri, fallbackMimeType, name)
        } catch (_: IllegalArgumentException) {
            null
        }
        return created ?: throw IOException("The backup folder can't be written to")
    }
}

/**
 * SAF-backed [BackupFileSlot] that looks up existing files by display name and tracks newly
 * created documents so an aborted export can roll back or remove partial files.
 */
internal class SafBackupSlot(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    private val displayName: String,
    private val fallbackMimeType: String,
) : BackupFileSlot {
    private var resolvedUri: Uri? = null
    private var createdByUs = false
    private var lookupComplete = false
    override var originalSize: Long? = null
        private set

    override fun openInput(): InputStream? {
        // Bind even a confirmed absence to this snapshot. A second lookup during openOutput
        // could otherwise truncate a document that wasn't included in the rollback snapshot.
        if (!lookupComplete) {
            val child = SafBackupResolver.findChild(resolver, treeUri, displayName)
            resolvedUri = child?.uri
            originalSize = child?.size
            lookupComplete = true
        }
        val uri = resolvedUri ?: return null
        val stream = try {
            resolver.openInputStream(uri)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Couldn't read existing backup file $displayName before overwriting", e)
        }
        return stream ?: throw IOException("Couldn't read existing backup file $displayName before overwriting")
    }

    /** Empties the file if it exists: "w" alone can leave the end of a longer, older backup in place. */
    override fun openOutput(): OutputStream {
        check(lookupComplete) { "Backup target must be resolved before writing" }
        val uri = resolvedUri ?: SafBackupResolver.createChildDocumentUri(
            resolver = resolver,
            treeUri = treeUri,
            name = displayName,
            fallbackMimeType = fallbackMimeType,
        ).also {
            resolvedUri = it
            createdByUs = true
        }
        return resolver.openOutputStream(uri, "wt")
            ?: throw IOException("The backup folder can't be written to")
    }

    override fun deleteIfPossible() {
        val uri = resolvedUri ?: return
        if (!createdByUs) return
        if (!DocumentsContract.deleteDocument(resolver, uri)) throw IOException("Couldn't remove partial backup")
        resolvedUri = null
        createdByUs = false
    }
}

/**
 * Validated backup files staged in cache before mutating live preferences or the live database.
 */
internal class StagedRestore(
    val preferences: Map<String, Any>?,
    val databaseFile: File?,
) {
    fun cleanup() {
        databaseFile?.let(PreferencesBackup::deleteDatabaseFiles)
    }
}

/**
 * Saves and restores a settings backup (a copy of the app's SharedPreferences XML file, beside
 * a copy of the database).
 *
 * Opening an existing backup for writing empties it, so [export] validates both sources into
 * staging AND snapshots any existing destination pair to cache before opening either destination
 * for writing. If writing either artifact fails mid-stream, any modified destination is restored
 * from its snapshot (or deleted if newly created) so a previous valid backup pair is not left
 * destroyed or mismatched.
 *
 * [stageRestore] copies and validates every selected restore URI in cache by content (never by
 * URI filename suffix, supporting opaque document-provider IDs) before live state is touched.
 * [replaceDatabaseAtomically] snapshots the prior live database files and swaps in a same-directory
 * temp copy, rolling back to the prior live database if the swap or post-swap checks fail.
 *
 * To restore preferences, copying the file over the live one is not enough: the process keeps the
 * preferences in memory, and its next write saves those old values back over the restored file.
 * The values are read here and written through the [SharedPreferences] editor instead.
 */
internal object PreferencesBackup {
    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private const val SQLITE_HEADER_MIN_BYTES = 100L
    private const val MAX_SNAPSHOT_ATTEMPTS = 3
    private const val ROOM_MASTER_TABLE = "room_master_table"

    /**
     * Validates and exports [preferences] and [database] to [preferencesSlot] and [databaseSlot].
     * All temporary staging and rollback snapshots are stored in [stagingDir] and deleted afterwards
     * unless rollback fails (in which case recovery snapshots are preserved on disk).
     */
    fun export(
        context: Context,
        preferences: File,
        database: SupportSQLiteDatabase,
        stagingDir: File,
        preferencesSlot: BackupFileSlot,
        databaseSlot: BackupFileSlot,
    ) {
        val stagedDb = File.createTempFile("backup-db-", ".tmp", stagingDir)
        var prevPrefsSnapshot: File? = null
        var prevDbSnapshot: File? = null
        var prefsTouched = false
        var dbTouched = false
        var keepPrefsSnapshot = false
        var keepDbSnapshot = false
        try {
            val settings = prepareSettings(preferences)
            prepareDatabase(context, database, stagedDb)

            prevPrefsSnapshot = snapshotSlot(preferencesSlot, stagingDir, "backup-prev-prefs-")
            prevDbSnapshot = snapshotSlot(databaseSlot, stagingDir, "backup-prev-db-")

            prefsTouched = true
            preferencesSlot.openOutput().use { out ->
                out.write(settings)
                out.flush()
            }

            dbTouched = true
            databaseSlot.openOutput().use { out ->
                stagedDb.inputStream().use { input -> input.copyTo(out) }
                out.flush()
            }
            settings.inputStream().use { verifyContents(preferencesSlot, it) }
            stagedDb.inputStream().use { verifyContents(databaseSlot, it) }
        } catch (error: Throwable) {
            if (prefsTouched && !rollbackSlot(preferencesSlot, prevPrefsSnapshot, error)) {
                keepPrefsSnapshot = true
            }
            if (dbTouched && !rollbackSlot(databaseSlot, prevDbSnapshot, error)) {
                keepDbSnapshot = true
            }
            throw error
        } finally {
            deleteDatabaseFiles(stagedDb)
            if (!keepPrefsSnapshot) prevPrefsSnapshot?.delete()
            if (!keepDbSnapshot) prevDbSnapshot?.delete()
        }
    }

    /**
     * Stages and validates up to two backup input streams completely in [stagingDir] before any
     * live preferences or database files are modified. Files are classified strictly by content
     * (SQLite header + integrity check + Room schema/migration compatibility vs SharedPreferences
     * XML `<map>`), never by URI suffix.
     */
    fun stageRestore(
        context: Context,
        inputs: List<() -> InputStream?>,
        stagingDir: File,
    ): StagedRestore {
        var parsedPreferences: Map<String, Any>? = null
        var stagedDatabase: File? = null
        val selected = inputs.take(2)
        if (selected.isEmpty()) throw IOException("No backup files selected")
        try {
            for (openInput in selected) {
                val temp = File.createTempFile("restore-stage-", ".tmp", stagingDir)
                var keepTemp = false
                try {
                    val stream = openInput() ?: throw IOException("Couldn't open backup file")
                    stream.use { input ->
                        FileOutputStream(temp).use { out ->
                            input.copyTo(out)
                            out.flush()
                            runCatching { out.fd.sync() }
                        }
                    }
                    when {
                        startsWithSqliteHeader(temp) -> {
                            validateDatabase(context, temp)
                            if (stagedDatabase != null) throw IOException("Multiple database files selected")
                            stagedDatabase = temp
                            keepTemp = true
                        }
                        else -> {
                            val values = temp.inputStream().use(::read)
                                ?: throw IOException("Selected file is not a valid ThystTV backup")
                            if (parsedPreferences != null) throw IOException("Multiple preferences files selected")
                            parsedPreferences = values - BackupSettingsSchema.accountKeys
                        }
                    }
                } finally {
                    if (!keepTemp) deleteDatabaseFiles(temp)
                }
            }
            if (parsedPreferences == null && stagedDatabase == null) {
                throw IOException("No valid backup files found")
            }
            return StagedRestore(parsedPreferences, stagedDatabase)
        } catch (error: Throwable) {
            stagedDatabase?.let(::deleteDatabaseFiles)
            throw error
        }
    }

    /**
     * Atomically replaces [liveDatabase] with the already-validated [stagedDatabase].
     *
     * Stages and validates the same-directory temp replacement before invoking [beforeSwap]
     * (closing/quiescing Room), then snapshots the now-quiesced live DB + WAL/SHM files into a
     * unique recovery directory before mutating the live files. If the swap, post-swap
     * verification, or [afterSwap] fails, live files are restored from this attempt's unique
     * recovery directory.
     *
     * Only THIS attempt's recovery directory is deleted when this attempt's swap or rollback
     * succeeds; earlier failed rollback directories are never overwritten or removed.
     */
    fun replaceDatabaseAtomically(
        context: Context,
        stagedDatabase: File,
        liveDatabase: File,
        beforeSwap: () -> Unit = {},
        afterSwap: () -> Unit = {},
        snapshotFile: ((source: File, destination: File) -> Unit)? = null,
        swapFile: ((tempReplacement: File, target: File) -> Unit)? = null,
        rollbackFile: ((backup: File, target: File) -> Unit)? = null,
    ) {
        validateDatabase(context, stagedDatabase)
        val parent = liveDatabase.parentFile ?: throw IOException("Invalid database directory")
        if (!parent.exists()) parent.mkdirs()

        val attemptToken = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val tempReplacement = File(parent, "${liveDatabase.name}.restore-$attemptToken.tmp")
        val liveWal = File(parent, "${liveDatabase.name}-wal")
        val liveShm = File(parent, "${liveDatabase.name}-shm")
        val recoveryDir = File(parent, "${liveDatabase.name}.rollback-$attemptToken")
        val prevDbBackup = File(recoveryDir, liveDatabase.name)
        val prevWalBackup = File(recoveryDir, "${liveDatabase.name}-wal")
        val prevShmBackup = File(recoveryDir, "${liveDatabase.name}-shm")

        var hadLiveDb = false
        var hadLiveWal = false
        var hadLiveShm = false
        var liveMutated = false
        var preserveRecoveryCopies = false

        try {
            copyFileSynced(stagedDatabase, tempReplacement)
            validateDatabase(context, tempReplacement)
            val expectedLength = tempReplacement.length()

            // Quiesce Room FIRST (beforeSwap closes AppDatabase) so live DB + WAL + SHM are
            // snapshotted in a consistent quiesced state with no concurrent writer or checkpoint.
            beforeSwap()

            if (liveDatabase.exists() || liveWal.exists() || liveShm.exists()) {
                if (!recoveryDir.mkdirs() && !recoveryDir.isDirectory) {
                    throw IOException("Couldn't create database recovery directory")
                }
                val copySnapshot = snapshotFile ?: ::copyFileSynced
                if (liveDatabase.exists()) {
                    copySnapshot(liveDatabase, prevDbBackup)
                    hadLiveDb = true
                }
                if (liveWal.exists()) {
                    copySnapshot(liveWal, prevWalBackup)
                    hadLiveWal = true
                }
                if (liveShm.exists()) {
                    copySnapshot(liveShm, prevShmBackup)
                    hadLiveShm = true
                }
            }

            liveMutated = true
            liveShm.delete()
            liveWal.delete()

            if (swapFile != null) {
                swapFile(tempReplacement, liveDatabase)
            } else {
                replaceFile(tempReplacement, liveDatabase)
            }

            if (!liveDatabase.exists() ||
                liveDatabase.length() != expectedLength ||
                !startsWithSqliteHeader(liveDatabase)
            ) {
                throw IOException("Replaced database verification failed")
            }
            afterSwap()
        } catch (error: Throwable) {
            if (liveMutated) {
                preserveRecoveryCopies = true
                val rollbackResult = runCatching {
                    val restore = rollbackFile ?: ::restoreFromBackupCopy
                    if (hadLiveDb) {
                        if (!prevDbBackup.exists()) throw IOException("Missing database recovery copy")
                        restore(prevDbBackup, liveDatabase)
                    } else {
                        liveDatabase.delete()
                    }
                    if (hadLiveWal) {
                        if (!prevWalBackup.exists()) throw IOException("Missing WAL recovery copy")
                        restore(prevWalBackup, liveWal)
                    } else {
                        liveWal.delete()
                    }
                    if (hadLiveShm) {
                        if (!prevShmBackup.exists()) throw IOException("Missing SHM recovery copy")
                        restore(prevShmBackup, liveShm)
                    } else {
                        liveShm.delete()
                    }
                }
                if (rollbackResult.isSuccess) {
                    preserveRecoveryCopies = false
                } else {
                    rollbackResult.exceptionOrNull()?.let { rollbackError ->
                        error.addSuppressed(rollbackError)
                    }
                }
            }
            throw error
        } finally {
            deleteDatabaseFiles(tempReplacement)
            if (!preserveRecoveryCopies && recoveryDir.exists()) {
                recoveryDir.deleteRecursively()
            }
        }
    }

    internal fun snapshotSlot(slot: BackupFileSlot, stagingDir: File, prefix: String): File? {
        val input = slot.openInput() ?: return null
        var snapshot: File? = null
        return try {
            input.use { stream ->
                val temp = File.createTempFile(prefix, ".bak", stagingDir)
                snapshot = temp
                FileOutputStream(temp).use { out ->
                    stream.copyTo(out)
                    out.flush()
                    out.fd.sync()
                }
                temp
            }.also { temp ->
                val expected = slot.originalSize
                if (expected == null) {
                    // A cloud stream can return an early EOF without reporting an error.
                    temp.inputStream().use { verifyContents(slot, it) }
                } else if (temp.length() != expected) {
                    throw IOException("Incomplete backup snapshot")
                }
            }
        } catch (e: Exception) {
            snapshot?.delete()
            throw IOException("Couldn't snapshot existing backup before overwriting", e)
        }
    }

    private fun verifyContents(slot: BackupFileSlot, expected: InputStream) {
        val input = slot.openInput() ?: throw IOException("Missing backup document")
        DataInputStream(input).use { actual ->
            val original = ByteArray(DEFAULT_BUFFER_SIZE)
            val readBack = ByteArray(original.size)
            while (true) {
                val count = expected.read(original)
                if (count < 0) break
                actual.readFully(readBack, 0, count)
                if ((0 until count).any { original[it] != readBack[it] }) throw IOException("Backup content mismatch")
            }
            if (actual.read() != -1) throw IOException("Unexpected trailing backup data")
        }
    }

    private fun rollbackSlot(slot: BackupFileSlot, snapshot: File?, cause: Throwable): Boolean {
        val result = runCatching {
            if (snapshot != null) {
                snapshot.inputStream().use { input ->
                    slot.openOutput().use { out ->
                        input.copyTo(out)
                        out.flush()
                    }
                }
                snapshot.inputStream().use { verifyContents(slot, it) }
            } else {
                slot.deleteIfPossible()
            }
        }
        result.exceptionOrNull()?.let { rollbackError ->
            cause.addSuppressed(rollbackError)
        }
        return result.isSuccess
    }

    private fun restoreFromBackupCopy(backup: File, target: File) {
        val parent = target.parentFile ?: throw IOException("Invalid database directory")
        val stagedRollback = File(parent, "${target.name}.rollback-${UUID.randomUUID()}.tmp")
        try {
            copyFileSynced(backup, stagedRollback)
            replaceFile(stagedRollback, target)
        } finally {
            stagedRollback.delete()
        }
    }

    private fun copyFileSynced(source: File, destination: File) {
        source.inputStream().use { input ->
            FileOutputStream(destination).use { out ->
                input.copyTo(out)
                out.flush()
                runCatching { out.fd.sync() }
            }
        }
    }

    private fun replaceFile(source: File, target: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val srcPath = source.toPath()
            val dstPath = target.toPath()
            try {
                Files.move(
                    srcPath,
                    dstPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                return
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING)
                return
            }
        }
        if (!source.renameTo(target)) {
            throw IOException("Couldn't replace ${target.name}")
        }
    }

    private fun prepareSettings(source: File): ByteArray {
        val settings = source.readBytes()
        val values = read(settings.inputStream()) ?: throw IOException("The settings file can't be restored")
        if (values.keys.any { it in BackupSettingsSchema.accountKeys }) {
            throw IOException("Account migration must finish before exporting settings")
        }
        return settings
    }

    // A blocked TRUNCATE checkpoint returns a result row even when committed pages are still
    // in the WAL. A copy of the main file alone could pass quick_check but omit those rows.
    private fun requireCompleteCheckpoint(cursor: Cursor) {
        if (cursor.columnCount != 3 || !cursor.moveToFirst() ||
            (0..2).any { cursor.getType(it) != Cursor.FIELD_TYPE_INTEGER }
        ) {
            throw IOException("Missing database checkpoint result")
        }
        val busy = cursor.getLong(0)
        val pages = cursor.getLong(1)
        val copied = cursor.getLong(2)
        // SQLite reports two -1 counts when this database doesn't use WAL.
        if (busy != 0L || pages !in -1L..0L || pages != copied) {
            throw IOException("Incomplete database checkpoint")
        }
    }

    private fun prepareDatabase(context: Context, database: SupportSQLiteDatabase, staging: File) {
        val source = File(database.path ?: throw IOException("Missing database path"))
        val wal = File("${source.path}-wal")
        for (attempt in 1..MAX_SNAPSHOT_ATTEMPTS) {
            database.query("PRAGMA main.wal_checkpoint(TRUNCATE)").use(::requireCompleteCheckpoint)
            // A writer can commit between the checkpoint and BEGIN. Release the lock before
            // retrying the checkpoint. Only an empty WAL rules out a concurrent page copy.
            database.beginTransaction()
            try {
                if (wal.length() != 0L) continue
                copyFileSynced(source, staging)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            // Avoid holding the lock during Room validation and provider I/O.
            validateDatabase(context, staging)
            return
        }
        throw IOException("Database changed during backup")
    }

    internal fun startsWithSqliteHeader(file: File): Boolean {
        if (!file.exists() || file.length() < SQLITE_HEADER.size) return false
        val header = ByteArray(SQLITE_HEADER.size)
        val read = file.inputStream().use { it.read(header) }
        return read == SQLITE_HEADER.size && header.contentEquals(SQLITE_HEADER)
    }

    internal fun deleteDatabaseFiles(file: File) {
        file.delete()
        File("${file.path}-wal").delete()
        File("${file.path}-shm").delete()
        File("${file.path}-journal").delete()
    }

    internal fun validateDatabase(context: Context, file: File) {
        if (!file.exists() || file.length() < SQLITE_HEADER_MIN_BYTES || !startsWithSqliteHeader(file)) {
            throw IOException("The database file can't be restored")
        }
        try {
            SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { db ->
                db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    if (!cursor.moveToFirst() || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                        throw IOException("The database file failed integrity check")
                    }
                }
                db.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (!cursor.moveToFirst()) {
                        throw IOException("The database file has an unreadable schema version")
                    }
                    val version = cursor.getInt(0)
                    if (version <= 0 || version > AppDatabase.VERSION) {
                        throw IOException("Unsupported database schema version: $version")
                    }
                }
            }

            // Validate genuine Room schema & migration compatibility on a unique scratch copy so
            // incompatible or partial databases are rejected before live Room is ever closed.
            val appContext = context.applicationContext ?: context
            val scratchDbName = "v-${java.lang.Long.toUnsignedString(UUID.randomUUID().mostSignificantBits, 36)}.db"
            val scratchFile = appContext.getDatabasePath(scratchDbName)
            scratchFile.parentFile?.mkdirs()
            var roomDb: AppDatabase? = null
            try {
                copyFileSynced(file, scratchFile)
                roomDb = Room.databaseBuilder(appContext, AppDatabase::class.java, scratchDbName)
                    .addMigrations(*AppDatabase.ALL_MIGRATIONS)
                    .allowMainThreadQueries()
                    .build()
                val db = roomDb.openHelper.writableDatabase
                val existingTables = HashSet<String>()
                db.query("SELECT name FROM sqlite_master WHERE type='table'").use { cursor ->
                    while (cursor.moveToNext()) {
                        cursor.getString(0)?.let(existingTables::add)
                    }
                }
                val requiredTables = AppDatabase.REQUIRED_TABLES + ROOM_MASTER_TABLE
                val missingTables = requiredTables - existingTables
                if (missingTables.isNotEmpty()) {
                    throw IOException(
                        "The database file is missing required tables: ${missingTables.sorted().joinToString()}",
                    )
                }
            } finally {
                runCatching { roomDb?.close() }
                deleteDatabaseFiles(scratchFile)
                runCatching { appContext.deleteDatabase(scratchDbName) }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: SQLiteException) {
            throw IOException("The database file can't be restored", e)
        } catch (e: RuntimeException) {
            throw IOException("The database file is not a valid ThystTV database", e)
        }
    }

    /** Reject the entire file on any malformed entry, before opening a live editor or closing Room. */
    fun read(input: InputStream): Map<String, Any>? = try {
        readMap(input)?.takeIf(BackupSettingsSchema::accepts)
    } catch (e: XmlPullParserException) {
        null
    }

    private fun readMap(input: InputStream): Map<String, Any>? {
        val parser = Xml.newPullParser()
        parser.setInput(input, null)
        val values = LinkedHashMap<String, Any>()
        val names = HashSet<String>()
        if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "map") return null
        while (parser.nextTag() == XmlPullParser.START_TAG) {
            val name = parser.getAttributeValue(null, "name") ?: return null
            if (name.isBlank() || !names.add(name)) return null
            if (parser.name == "null") {
                // Android's XML writer can encode an absent value explicitly.
                if (parser.nextText().isNotEmpty()) return null
                continue
            }
            values[name] = readValue(parser) ?: return null
        }
        if (parser.name != "map" || parser.depth != 1) return null
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.TEXT || !parser.isWhitespace) return null
        }
        return values
    }

    /** Keep the device's OAuth client configuration paired with its separately stored tokens. */
    fun restore(preferences: SharedPreferences, values: Map<String, Any>, account: SharedPreferences): Boolean {
        if (!BackupSettingsSchema.accepts(values) || values.keys.any { it in BackupSettingsSchema.accountKeys }) {
            return false
        }
        val settings = if (BackupSettingsSchema.hasActiveAccount(account)) {
            val clients = BackupSettingsSchema.clientKeys
            (values - clients) + preferences.all.filterKeys { it in clients }
        } else {
            values
        }
        val editor = preferences.edit().clear()
        settings.forEach { (key, value) ->
            @Suppress("UNCHECKED_CAST")
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value as Set<String>)
            }
        }
        return editor.commit()
    }

    private fun readValue(parser: XmlPullParser): Any? {
        val tag = parser.name
        if (tag == "string") return parser.nextText()
        if (tag == "set") return readSet(parser)
        val attribute = parser.getAttributeValue(null, "value") ?: return null
        if (parser.nextText().isNotEmpty()) return null
        return when (tag) {
            "boolean" -> attribute.toBooleanStrictOrNull()
            "int" -> attribute.toIntOrNull()
            "long" -> attribute.toLongOrNull()
            "float" -> attribute.toFloatOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
    }

    private fun readSet(parser: XmlPullParser): Set<String>? {
        val set = LinkedHashSet<String>()
        while (parser.nextTag() == XmlPullParser.START_TAG) {
            if (parser.name != "string") return null
            set.add(parser.nextText())
        }
        return set.takeIf { parser.name == "set" }
    }
}
