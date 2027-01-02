package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import com.github.andreyasadchy.xtra.db.VideoPositionsDao
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.repository.TwitchVodResumeConsent
import com.github.andreyasadchy.xtra.repository.VodPositionOwner
import com.github.andreyasadchy.xtra.repository.ownsStart
import com.github.andreyasadchy.xtra.util.C as Prefs
import com.github.andreyasadchy.xtra.repository.OfflineRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [23, 28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PlaybackPositionSaveTest {
    @Test fun `background and exit save the exact verified position only for the accepted viewer and source`() {
        val context = RuntimeEnvironment.getApplication()
        val accounts = context.getSharedPreferences("accounts", 0)
        accounts.edit().putString(Prefs.USER_ID, "7").apply()
        val consent = TwitchVodResumeConsent(accounts)
        consent.setSync("7", true)
        consent.setWrite("7", true)
        consent.rememberSave("7", "42", 35_000L)
        val owner = VodPositionOwner("7", 42L, consent)
        val positions = mock<VideoPositionsDao>()
        val repository = PlayerRepository(null, null, mock(), mock(), kotlinx.serialization.json.Json, mock(), mock(), mock(), positions)
        val player = mock<androidx.media3.common.Player>()
        whenever(player.currentTracks).thenReturn(Tracks(listOf(Tracks.Group(
            TrackGroup(Format.Builder().setSampleMimeType("video/avc").build()), false,
            intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true)))))
        whenever(player.currentMediaItem).thenReturn(MediaItem.Builder().setMediaId("video:42").build())
        val session = mock<MediaSession>()
        whenever(session.player).thenReturn(player)
        val service = mock<PlaybackService>(defaultAnswer = Mockito.CALLS_REAL_METHODS)
        doReturn(context.packageName).whenever(service).packageName
        doReturn(context.prefs()).whenever(service).getSharedPreferences(any(), any())
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        ReflectionHelpers.setField(service, "statsScope", scope)
        ReflectionHelpers.setField(service, "mediaSession", session)
        ReflectionHelpers.setField(service, "sourceRequest", "accepted")
        ReflectionHelpers.setField(service, "playerRepository", repository)
        ReflectionHelpers.setField(service, "videoId", 42L)
        fun save(method: String, ms: Long) {
            whenever(player.currentPosition).thenReturn(ms)
            ReflectionHelpers.callInstanceMethod<Unit>(service, method)
            // Synchronize with the actual insert and checkpoint, including the IO dispatcher hop.
            runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() } }
            verify(positions).insert(argThat { id == 42L && position == ms })
        }
        PlaybackSessionOwner.register(player, confirmVodOwner = service::confirmVodOwner)
        try {
            // The screen stopped before the service's result or Twitch's position reached it.
            PlaybackSessionOwner.offerVodOwner("fresh", VodPositionOwner("7", 42L, consent, originMs = 35_000L))
            service.acceptVideo(42L, "older")
            save("updateSavedPosition", 40_000L)
            assertFalse(consent.ownsStart("7", "42", 40_000L, 35L))
            service.acceptVideo(42L, "fresh")
            save("updateSavedPosition", 50_000L)
            ReflectionHelpers.setField(service, "sourceRequest", null) // onTaskRemoved clears it before saving.
            save("savePosition", 55_000L)
            assertFalse(consent.ownsStart("7", "42", 55_000L, null))
            assertFalse(consent.ownsStart("7", "42", 55_000L, 34L))
            assertTrue(consent.ownsStart("7", "42", 55_000L, 35L))
            assertEquals(null, PlaybackSessionOwner.takeVodOwner("fresh"))

            service.acceptVideo(42L, "accepted")
            PlaybackSessionOwner.confirmVodOwner("stale", owner)
            PlaybackSessionOwner.confirmVodOwner("accepted", VodPositionOwner("7", 43L, consent))
            save("updateSavedPosition", 65_000L)
            assertFalse(consent.ownsStart("7", "42", 65_000L, 35L))
            PlaybackSessionOwner.confirmVodOwner("accepted", owner)
            consent.setWrite("7", false)
            save("updateSavedPosition", 95_137L)
            assertTrue(consent.ownsStart("7", "42", 95_137L, 35L))
            save("savePosition", 100_987L)
            assertTrue(consent.ownsStart("7", "42", 100_987L, 35L))
            assertFalse(consent.ownsStart("7", "42", 95_137L, 35L))
            accounts.edit().putString(Prefs.USER_ID, "8").apply()
            consent.setSync("8", true)
            consent.setWrite("8", true)
            save("savePosition", 120_000L)
            assertFalse(consent.ownsStart("8", "42", 120_000L, 35L))
        } finally {
            PlaybackSessionOwner.unregister(player)
            scope.cancel()
            dispatcher.close()
        }
    }

    @Test fun `close captures loaded online and offline positions before IO and media clear`() {
        val context = RuntimeEnvironment.getApplication()
        for (offline in listOf(false, true)) {
            val exo = ExoPlayer.Builder(context).build()
            val tracks = Tracks(listOf(Tracks.Group(
                TrackGroup(Format.Builder().setSampleMimeType("video/avc").build()), false,
                intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
            val player = object : ForwardingSimpleBasePlayer(object : ForwardingPlayer(exo) {
                override fun getCurrentTracks() = tracks
            }) {}
            player.setMediaItem(MediaItem.fromUri("https://example.com/video.mp4"), 637_000L)
            val session = mock<MediaSession>()
            whenever(session.player).thenReturn(player)
            val service = mock<PlaybackService>(defaultAnswer = Mockito.CALLS_REAL_METHODS)
            service.liveDvr = mock()
            doReturn(context.packageName).whenever(service).packageName
            doReturn(context.prefs()).whenever(service).getSharedPreferences(any(), any())
            val onlineRepository = mock<PlayerRepository>()
            val offlineRepository = mock<OfflineRepository>()
            val saved = LinkedBlockingQueue<Pair<Long, Long>>()
            runBlocking {
                whenever(onlineRepository.saveVideoPosition(any(), anyOrNull())).thenAnswer {
                    val position = it.getArgument<VideoPosition>(0)
                    saved.add(position.id to position.position)
                    Unit
                }
                whenever(offlineRepository.updateVideoPosition(any(), any())).thenAnswer {
                    saved.add(it.getArgument<Int>(0).toLong() to it.getArgument<Long>(1))
                    Unit
                }
            }
            val errors = LinkedBlockingQueue<Throwable>()
            val executor = Executors.newSingleThreadExecutor()
            val dispatcher = executor.asCoroutineDispatcher()
            val scope = CoroutineScope(dispatcher + SupervisorJob() + CoroutineExceptionHandler { _, error -> errors.add(error) })
            val gate = CountDownLatch(1)
            executor.submit { gate.await() }
            ReflectionHelpers.setField(service, "statsScope", scope)
            ReflectionHelpers.setField(service, "mediaSession", session)
            ReflectionHelpers.setField(service, "sourceRequest", "accepted")
            ReflectionHelpers.setField(service, "playerRepository", onlineRepository)
            ReflectionHelpers.setField(service, "offlineRepository", offlineRepository)
            if (offline) ReflectionHelpers.setField(service, "offlineVideoId", 42)
            else ReflectionHelpers.setField(service, "videoId", 42L)
            try {
                service.closeSource("accepted", disconnect = false)
                assertNull(player.currentMediaItem)
                gate.countDown() // IO deliberately runs after the player has been cleared.
                assertEquals(42L to 637_000L, saved.poll(3, TimeUnit.SECONDS))
                assertTrue("Player must never be accessed on IO: $errors", errors.isEmpty())
            } finally {
                gate.countDown()
                scope.cancel()
                dispatcher.close()
                player.release()
            }
        }
    }
}
