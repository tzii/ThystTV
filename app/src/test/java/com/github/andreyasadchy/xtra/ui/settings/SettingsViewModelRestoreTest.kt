package com.github.andreyasadchy.xtra.ui.settings

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ShownNotification
import com.github.andreyasadchy.xtra.model.id.ValidationResponse
import com.github.andreyasadchy.xtra.repository.AuthRepository
import com.github.andreyasadchy.xtra.ui.main.MainViewModel
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class SettingsViewModelRestoreTest {
    private val validPrefsXml = """
        <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
        <map>
            <int name="landscape_chat_width" value="320" />
            <string name="ui_language">de</string>
            <int name="chat_limit" value="250" />
        </map>
    """.trimIndent()

    private lateinit var folder: File
    private lateinit var stagingDir: File
    private lateinit var liveDbDir: File
    private lateinit var liveDb: File
    private lateinit var backupPrefsFile: File
    private lateinit var backupDbFile: File
    private lateinit var appDatabase: AppDatabase
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        folder = Files.createTempDirectory("settings-vm-restore-test").toFile()
        stagingDir = File(folder, "staging").apply { mkdirs() }
        liveDbDir = File(folder, "databases").apply { mkdirs() }
        liveDb = File(liveDbDir, "database").also { createThystTvDb(it, "live-original") }
        backupPrefsFile = File(folder, "prefs.xml").apply { writeText(validPrefsXml) }
        backupDbFile = File(folder, "backup.db").also { createThystTvDb(it, "restored-backup") }

        val context = RuntimeEnvironment.getApplication()
        context.prefs().edit().clear().putString("ui_language", "en").commit()

        appDatabase = mock()
        viewModel = SettingsViewModel(
            applicationContext = context,
            playerRepository = mock(),
            offlineRepository = mock(),
            recentSearchRepository = mock(),
            shownNotificationsRepository = mock(),
            notificationUsersRepository = mock(),
            graphQLRepository = mock(),
            helixRepository = mock(),
            appDatabase = appDatabase,
            httpEngine = null,
            cronetEngine = null,
            cronetExecutor = mock(),
            okHttpClient = OkHttpClient(),
            updater = mock(),
            json = Json,
        )
    }

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    private var fixtureDbCounter = 0

    private fun createThystTvDb(file: File, markerValue: String) {
        val ctx = RuntimeEnvironment.getApplication()
        val tempName = "f${++fixtureDbCounter}.db"
        val tempFile = ctx.getDatabasePath(tempName)
        ctx.deleteDatabase(tempName)
        tempFile.parentFile?.mkdirs()
        val roomDb = Room.databaseBuilder(ctx, AppDatabase::class.java, tempName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .build()
        try {
            roomDb.shownNotificationsDao().insertList(listOf(ShownNotification(markerValue, 1L)))
        } finally {
            roomDb.close()
        }
        try {
            file.parentFile?.mkdirs()
            file.delete()
            tempFile.copyTo(file, overwrite = true)
        } finally {
            PreferencesBackup.deleteDatabaseFiles(tempFile)
            ctx.deleteDatabase(tempName)
        }
    }

    private fun createPartialMissingTablesDb(file: File) {
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA user_version = ${AppDatabase.VERSION}")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS videos (id INTEGER PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS recent_emotes (name TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS video_positions (id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE IF NOT EXISTS local_follows (id INTEGER PRIMARY KEY)")
        }
    }

    private fun createUnrelatedDb(file: File) {
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA user_version = 1")
            db.execSQL("CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY, text TEXT)")
            db.execSQL("INSERT INTO notes (id, text) VALUES (1, 'unrelated')")
        }
    }

    private fun readMarker(file: File): String =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT channelId FROM shown_notifications LIMIT 1", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
        }

    @Test
    fun `cold startup validates all original tokens after foreign and omitted client settings`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val account = context.tokenPrefs()
        account.edit().clear().putString(C.USER_ID, "42").putString(C.USERNAME, "viewer")
            .putString(C.TOKEN, "helix").putString(C.GQL_TOKEN2, "gql").putString(C.GQL_TOKEN_WEB, "web").commit()
        val originalAccount = account.all
        val prefs = context.prefs()
        prefs.edit().putString(C.HELIX_CLIENT_ID, "local-helix").putString(C.HELIX_REDIRECT, "local-redirect")
            .putString(C.GQL_CLIENT_ID2, "local-gql").putString(C.GQL_CLIENT_ID_WEB, "local-web").commit()
        val originalClients = prefs.all.filterKeys { it in BackupSettingsSchema.clientKeys }
        val foreign = validPrefsXml.replace("</map>", """
            <int name="settings_version" value="12" />
            <string name="helix_client_id">other-helix</string>
            <string name="gql_client_id2">other-gql</string>
            <string name="gql_client_id_web">other-web</string>
            <string name="gql_redirect2">other-redirect</string>
            <boolean name="enable_integrity" value="true" />
            </map>""")
        for (xml in listOf(foreign, validPrefsXml)) {
            viewModel.executeRestore(
                inputs = listOf({ xml.byteInputStream() }),
                networkLibrary = null, gqlHeaders = emptyMap(), helixHeaders = emptyMap(),
                stagingDir = stagingDir, applyPostRestore = {},
                showErrorToast = { throw AssertionError("Unexpected restore failure") },
            )
            assertEquals("de", prefs.getString(C.UI_LANGUAGE, null))
            assertEquals(originalClients, prefs.all.filterKeys { it in BackupSettingsSchema.clientKeys })

            // A fresh Activity and MainViewModel rebuild the headers from persistent preferences.
            val auth = mock<AuthRepository>()
            whenever(auth.validate(null, "Bearer helix")).thenReturn(ValidationResponse("local-helix"))
            whenever(auth.validate(null, "OAuth gql")).thenReturn(ValidationResponse("local-gql"))
            whenever(auth.validate(null, "OAuth web")).thenReturn(ValidationResponse("local-web"))
            val startup = MainViewModel(context, mock(), mock(), mock(), auth, null, null, mock(), mock(), mock(), Json)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            startup.validate(
                null, TwitchApiHelper.getGQLHeaders(activity, true), activity.prefs().getString(C.GQL_CLIENT_ID_WEB, null),
                TwitchApiHelper.addTokenPrefixGQL(requireNotNull(activity.tokenPrefs().getString(C.GQL_TOKEN_WEB, null))),
                TwitchApiHelper.getHelixHeaders(activity), "42", "viewer", activity,
            )
            shadowOf(Looper.getMainLooper()).idle()
            verify(auth).validate(null, "Bearer helix")
            verify(auth).validate(null, "OAuth gql")
            verify(auth).validate(null, "OAuth web")
            assertNull(ShadowToast.getLatestToast())
            assertEquals(originalAccount, account.all)
        }
    }

    @Test
    fun `incompatible settings paired with a valid database fail before either live store changes`() = runBlocking {
        val prefs = RuntimeEnvironment.getApplication().prefs()
        prefs.edit().putInt("settings_version", 12).commit()
        val original = prefs.all
        val rejected = AtomicInteger()
        val wrongVersionType = validPrefsXml.replace("</map>", """<string name="settings_version">12</string></map>""")
        val invalid = listOf(
            "<map/>", """<map><string name="unrelated">x</string></map>""", wrongVersionType,
            """<map><int name="settings_version" value="12"/><string name="columnsPortrait">broken</string></map>""",
            """<map><string name="theme">dark</string><string name="ui_language">en</string></map>""",
            validPrefsXml.replace("</map>", """<string name="columnsLandscape">broken</string></map>"""),
        )
        for (xml in invalid) {
            viewModel.executeRestore(
                inputs = listOf({ backupDbFile.inputStream() }, { xml.byteInputStream() }),
                networkLibrary = null,
                gqlHeaders = emptyMap(),
                helixHeaders = emptyMap(),
                liveDatabase = liveDb,
                stagingDir = stagingDir,
                applyPostRestore = { throw AssertionError("Unexpected post-restore hook") },
                clearContinueWatchingOwnership = { throw AssertionError("Unexpected ownership reset") },
                showErrorToast = { rejected.incrementAndGet() },
                restartApp = { throw AssertionError("Unexpected restart") },
            )
            assertEquals(original, prefs.all)
            assertEquals(12, prefs.getInt("settings_version", 0))
            assertEquals("live-original", readMarker(liveDb))
            assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
        }
        verify(appDatabase, never()).close()
        assertEquals(invalid.size, rejected.get())
    }

    @Test
    fun `staging failure never closes Room database or restarts app`() = runBlocking {
        val unrelatedDb = File(folder, "unrelated.db").also(::createUnrelatedDb)
        val toastCount = AtomicInteger(0)
        val restartCount = AtomicInteger(0)

        viewModel.executeRestore(
            inputs = listOf({ backupPrefsFile.inputStream() }, { unrelatedDb.inputStream() }),
            networkLibrary = null,
            gqlHeaders = emptyMap(),
            helixHeaders = emptyMap(),
            liveDatabase = liveDb,
            stagingDir = stagingDir,
            applyPostRestore = {},
            clearContinueWatchingOwnership = {},
            showErrorToast = { toastCount.incrementAndGet() },
            restartApp = { restartCount.incrementAndGet() },
        )

        verify(appDatabase, never()).close()
        assertEquals(1, toastCount.get())
        assertEquals(0, restartCount.get())
        assertEquals("live-original", readMarker(liveDb))
        assertEquals("en", RuntimeEnvironment.getApplication().prefs().getString("ui_language", null))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `partial database missing Room schema or identity row is rejected before closing Room`() = runBlocking {
        val partialDb = File(folder, "partial.db").also(::createPartialMissingTablesDb)
        val toastCount = AtomicInteger(0)
        val restartCount = AtomicInteger(0)

        viewModel.executeRestore(
            inputs = listOf({ backupPrefsFile.inputStream() }, { partialDb.inputStream() }),
            networkLibrary = null,
            gqlHeaders = emptyMap(),
            helixHeaders = emptyMap(),
            liveDatabase = liveDb,
            stagingDir = stagingDir,
            applyPostRestore = {},
            clearContinueWatchingOwnership = {},
            showErrorToast = { toastCount.incrementAndGet() },
            restartApp = { restartCount.incrementAndGet() },
        )

        verify(appDatabase, never()).close()
        assertEquals(1, toastCount.get())
        assertEquals(0, restartCount.get())
        assertEquals("live-original", readMarker(liveDb))
        assertEquals("en", RuntimeEnvironment.getApplication().prefs().getString("ui_language", null))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `pre-swap failure before closing Room leaves database open and does not restart`() = runBlocking {
        val toastCount = AtomicInteger(0)
        val restartCount = AtomicInteger(0)

        viewModel.executeRestore(
            inputs = listOf({ backupPrefsFile.inputStream() }, { backupDbFile.inputStream() }),
            networkLibrary = null,
            gqlHeaders = emptyMap(),
            helixHeaders = emptyMap(),
            liveDatabase = liveDb,
            stagingDir = stagingDir,
            replaceDatabase = { _, _, _, _ ->
                // Fails before beforeSwap() / appDatabase.close() is called.
                throw IOException("temp replacement copy failed before close")
            },
            applyPostRestore = {},
            clearContinueWatchingOwnership = {},
            showErrorToast = { toastCount.incrementAndGet() },
            restartApp = { restartCount.incrementAndGet() },
        )

        verify(appDatabase, never()).close()
        assertEquals(1, toastCount.get())
        assertEquals(0, restartCount.get())
        assertEquals("live-original", readMarker(liveDb))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `snapshot failure after closing Room keeps live database intact and restarts cleanly`() = runBlocking {
        val toastCount = AtomicInteger(0)
        val restartCount = AtomicInteger(0)
        val stagingEmptyAtRestart = AtomicBoolean(false)

        viewModel.executeRestore(
            inputs = listOf({ backupPrefsFile.inputStream() }, { backupDbFile.inputStream() }),
            networkLibrary = null,
            gqlHeaders = emptyMap(),
            helixHeaders = emptyMap(),
            liveDatabase = liveDb,
            stagingDir = stagingDir,
            replaceDatabase = { stagedDb, targetLiveDb, beforeSwap, afterSwap ->
                PreferencesBackup.replaceDatabaseAtomically(
                    context = RuntimeEnvironment.getApplication(),
                    stagedDatabase = stagedDb,
                    liveDatabase = targetLiveDb,
                    beforeSwap = beforeSwap,
                    afterSwap = afterSwap,
                    snapshotFile = { _, _ -> throw IOException("simulated snapshot ENOSPC after close") },
                )
            },
            applyPostRestore = {},
            clearContinueWatchingOwnership = {},
            showErrorToast = { toastCount.incrementAndGet() },
            restartApp = {
                stagingEmptyAtRestart.set(stagingDir.listFiles().orEmpty().isEmpty())
                restartCount.incrementAndGet()
            },
        )

        verify(appDatabase, times(1)).close()
        assertEquals("live-original", readMarker(liveDb))
        assertEquals(1, toastCount.get())
        assertTrue("Staged files must be cleaned before restarting", stagingEmptyAtRestart.get())
        assertEquals(
            "Must restart cleanly if snapshot fails after appDatabase.close()",
            1,
            restartCount.get(),
        )
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `successful restore cleans staged files before restarting and survives cancellation in critical section`() = runBlocking {
        val enteredPostRestore = CompletableDeferred<Unit>()
        val allowPostRestoreFinish = CompletableDeferred<Unit>()
        val ownershipCleared = AtomicBoolean(false)
        val stagingEmptyAtRestart = AtomicBoolean(false)
        val restartCount = AtomicInteger(0)

        val job = launch(Dispatchers.Default) {
            viewModel.executeRestore(
                inputs = listOf({ backupPrefsFile.inputStream() }, { backupDbFile.inputStream() }),
                networkLibrary = null,
                gqlHeaders = emptyMap(),
                helixHeaders = emptyMap(),
                liveDatabase = liveDb,
                stagingDir = stagingDir,
                applyPostRestore = {
                    enteredPostRestore.complete(Unit)
                    allowPostRestoreFinish.await()
                },
                clearContinueWatchingOwnership = {
                    ownershipCleared.set(true)
                },
                showErrorToast = {},
                restartApp = {
                    stagingEmptyAtRestart.set(stagingDir.listFiles().orEmpty().isEmpty())
                    restartCount.incrementAndGet()
                },
            )
        }

        enteredPostRestore.await()
        // Cancel the outer coroutine while inside the NonCancellable critical section.
        job.cancel()
        allowPostRestoreFinish.complete(Unit)
        job.join()

        verify(appDatabase, times(1)).close()
        assertTrue("Continue Watching ownership must be cleared even after outer cancellation", ownershipCleared.get())
        assertTrue("Staged temp files must be deleted BEFORE invoking restartApp", stagingEmptyAtRestart.get())
        assertEquals(1, restartCount.get())
        assertEquals("restored-backup", readMarker(liveDb))
        assertEquals("de", RuntimeEnvironment.getApplication().prefs().getString("ui_language", null))
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `failure after closing Room rolls back live database, cleans staged files, and restarts cleanly`() = runBlocking {
        val toastCount = AtomicInteger(0)
        val restartCount = AtomicInteger(0)
        val stagingEmptyAtRestart = AtomicBoolean(false)

        viewModel.executeRestore(
            inputs = listOf({ backupPrefsFile.inputStream() }, { backupDbFile.inputStream() }),
            networkLibrary = null,
            gqlHeaders = emptyMap(),
            helixHeaders = emptyMap(),
            liveDatabase = liveDb,
            stagingDir = stagingDir,
            replaceDatabase = { stagedDb, targetLiveDb, beforeSwap, _ ->
                PreferencesBackup.replaceDatabaseAtomically(
                    context = RuntimeEnvironment.getApplication(),
                    stagedDatabase = stagedDb,
                    liveDatabase = targetLiveDb,
                    beforeSwap = beforeSwap,
                    afterSwap = { throw IOException("simulated prefs commit failure after close") },
                )
            },
            applyPostRestore = {},
            clearContinueWatchingOwnership = {},
            showErrorToast = { toastCount.incrementAndGet() },
            restartApp = {
                stagingEmptyAtRestart.set(stagingDir.listFiles().orEmpty().isEmpty())
                restartCount.incrementAndGet()
            },
        )

        verify(appDatabase, times(1)).close()
        assertEquals("live-original", readMarker(liveDb))
        assertEquals(1, toastCount.get())
        assertTrue("Staged files must be cleaned before restarting after post-close failure", stagingEmptyAtRestart.get())
        assertEquals(
            "Must restart cleanly after appDatabase.close() so app never runs with a closed singleton RoomDatabase",
            1,
            restartCount.get(),
        )
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }
}
