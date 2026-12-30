package com.github.andreyasadchy.xtra.ui.settings

import android.content.ContentResolver
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Xml
import com.github.andreyasadchy.xtra.db.AppDatabase
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
    fun findChildDocumentUri(resolver: ContentResolver, treeUri: Uri, name: String): Uri? {
        val parentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (idCol >= 0 && nameCol >= 0) {
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameCol) == name) {
                        val docId = cursor.getString(idCol)
                        if (!docId.isNullOrBlank()) {
                            return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        }
                    }
                }
            }
        }
        return null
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

    private fun existingUri(): Uri? {
        resolvedUri?.let { return it }
        return SafBackupResolver.findChildDocumentUri(resolver, treeUri, displayName)?.also {
            resolvedUri = it
        }
    }

    override fun openInput(): InputStream? {
        val uri = existingUri() ?: return null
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
        val uri = existingUri() ?: SafBackupResolver.createChildDocumentUri(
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
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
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
    internal val REQUIRED_DATABASE_TABLES = setOf(
        "room_master_table",
        "videos",
        "recent_emotes",
        "video_positions",
        "local_follows",
    )

    /**
     * Validates and exports [preferences] and [database] to [preferencesSlot] and [databaseSlot].
     * All temporary staging and rollback snapshots are stored in [stagingDir] and deleted afterwards
     * unless rollback fails (in which case recovery snapshots are preserved on disk).
     */
    fun export(
        preferences: File,
        database: File,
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
            prepareDatabase(database, stagedDb)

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
     * (SQLite header + integrity check vs SharedPreferences XML `<map>`), never by URI suffix.
     */
    fun stageRestore(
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
                            validateDatabase(temp)
                            if (stagedDatabase != null) throw IOException("Multiple database files selected")
                            stagedDatabase = temp
                            keepTemp = true
                        }
                        else -> {
                            val values = temp.inputStream().use(::read)
                                ?: throw IOException("Selected file is not a valid ThystTV backup")
                            if (parsedPreferences != null) throw IOException("Multiple preferences files selected")
                            parsedPreferences = values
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
     * Atomically replaces [liveDatabase] with the already-validated [stagedDatabase], snapshotting
     * any existing live DB + WAL/SHM files before invoking [beforeSwap] (e.g. closing Room) and
     * restoring them if the swap, post-swap verification, or [afterSwap] fails.
     *
     * Recovery copies are deleted only when the new swap succeeds or rollback succeeds completely;
     * if rollback itself fails, recovery copies are preserved on disk.
     */
    fun replaceDatabaseAtomically(
        stagedDatabase: File,
        liveDatabase: File,
        beforeSwap: () -> Unit = {},
        afterSwap: () -> Unit = {},
        swapFile: ((tempReplacement: File, target: File) -> Unit)? = null,
        rollbackFile: ((backup: File, target: File) -> Unit)? = null,
    ) {
        validateDatabase(stagedDatabase)
        val parent = liveDatabase.parentFile ?: throw IOException("Invalid database directory")
        if (!parent.exists()) parent.mkdirs()

        val tempReplacement = File(parent, "${liveDatabase.name}.restore.tmp")
        val liveWal = File(parent, "${liveDatabase.name}-wal")
        val liveShm = File(parent, "${liveDatabase.name}-shm")
        val prevDbBackup = File(parent, "${liveDatabase.name}.rollback.bak")
        val prevWalBackup = File(parent, "${liveDatabase.name}-wal.rollback.bak")
        val prevShmBackup = File(parent, "${liveDatabase.name}-shm.rollback.bak")

        var hadLiveDb = false
        var hadLiveWal = false
        var hadLiveShm = false
        var liveMutated = false
        var preserveRecoveryCopies = false

        try {
            copyFileSynced(stagedDatabase, tempReplacement)
            validateDatabase(tempReplacement)
            val expectedLength = tempReplacement.length()

            // Snapshot live DB files BEFORE calling beforeSwap() (closing Room) so a snapshot
            // failure leaves the singleton RoomDatabase open and untouched.
            if (liveDatabase.exists()) {
                copyFileSynced(liveDatabase, prevDbBackup)
                hadLiveDb = true
            }
            if (liveWal.exists()) {
                copyFileSynced(liveWal, prevWalBackup)
                hadLiveWal = true
            }
            if (liveShm.exists()) {
                copyFileSynced(liveShm, prevShmBackup)
                hadLiveShm = true
            }

            beforeSwap()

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
            if (!preserveRecoveryCopies) {
                prevDbBackup.delete()
                prevWalBackup.delete()
                prevShmBackup.delete()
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
                    runCatching { out.fd.sync() }
                }
                temp
            }
        } catch (e: Exception) {
            snapshot?.delete()
            throw IOException("Couldn't snapshot existing backup before overwriting", e)
        }
    }

    private fun rollbackSlot(slot: BackupFileSlot, snapshot: File?, cause: Throwable): Boolean {
        val result = runCatching {
            if (snapshot != null && snapshot.exists()) {
                slot.openOutput().use { out ->
                    snapshot.inputStream().use { input -> input.copyTo(out) }
                    out.flush()
                }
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
        val stagedRollback = File(parent, "${target.name}.rollback.tmp")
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
        if (read(settings.inputStream()) == null) throw IOException("The settings file can't be restored")
        return settings
    }

    private fun prepareDatabase(source: File, staging: File) {
        copyFileSynced(source, staging)
        validateDatabase(staging)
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

    internal fun validateDatabase(file: File) {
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
                val tables = HashSet<String>()
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        cursor.getString(0)?.let(tables::add)
                    }
                }
                if (!tables.containsAll(REQUIRED_DATABASE_TABLES)) {
                    throw IOException("The database file is not a valid ThystTV database")
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: SQLiteException) {
            throw IOException("The database file can't be restored", e)
        } catch (e: RuntimeException) {
            throw IOException("The database file can't be restored", e)
        }
    }

    /** Reads the backup, or returns null when it is not a SharedPreferences file. */
    fun read(input: InputStream): Map<String, Any>? = try {
        readMap(input)
    } catch (e: XmlPullParserException) {
        null
    }

    private fun readMap(input: InputStream): Map<String, Any>? {
        val parser = Xml.newPullParser()
        parser.setInput(input, null)
        val values = LinkedHashMap<String, Any>()
        var sawMap = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                if (parser.depth == 1) {
                    if (parser.name != "map") return null
                    sawMap = true
                } else if (parser.depth == 2) {
                    readValue(parser)?.let { (name, value) -> values[name] = value }
                }
            }
            event = parser.next()
        }
        return values.takeIf { sawMap }
    }

    /** Replaces every stored value with [values]; returns whether the write succeeded. */
    fun restore(preferences: SharedPreferences, values: Map<String, Any>): Boolean {
        val editor = preferences.edit().clear()
        values.forEach { (key, value) ->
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

    private fun readValue(parser: XmlPullParser): Pair<String, Any>? {
        val tag = parser.name
        val name = parser.getAttributeValue(null, "name") ?: return null
        val attribute = parser.getAttributeValue(null, "value")
        val value: Any? = when (tag) {
            "string" -> parser.nextText()
            "boolean" -> attribute?.toBooleanStrictOrNull()
            "int" -> attribute?.toIntOrNull()
            "long" -> attribute?.toLongOrNull()
            "float" -> attribute?.toFloatOrNull()
            "set" -> readSet(parser)
            else -> null
        }
        return value?.let { name to it }
    }

    private fun readSet(parser: XmlPullParser): Set<String> {
        val depth = parser.depth
        val set = LinkedHashSet<String>()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && parser.depth == depth)) break
            if (event == XmlPullParser.START_TAG && parser.name == "string") {
                set.add(parser.nextText())
            }
        }
        return set
    }
}
