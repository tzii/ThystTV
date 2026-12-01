package com.github.andreyasadchy.xtra.ui.main

import android.app.Application
import android.view.View
import android.view.ViewStub
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.media3.common.Player
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.player.PlaybackSessionOwner
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CastStripControllerTest {
    private class Screen(val lifecycle: ActivityController<AppCompatActivity>, val stub: ViewStub) {
        val activity: AppCompatActivity get() = lifecycle.get()
        val strip: View? get() = activity.findViewById<View>(R.id.castStrip)?.takeIf { it !is ViewStub }
    }

    private fun screen(): Screen {
        val lifecycle = Robolectric.buildActivity(AppCompatActivity::class.java)
        lifecycle.get().setTheme(R.style.BaseDarkTheme)
        lifecycle.create()
        val activity = lifecycle.get()
        val stub = ViewStub(activity, R.layout.view_cast_strip).apply {
            id = R.id.castStrip
            inflatedId = R.id.castStrip
        }
        activity.setContentView(FrameLayout(activity).apply { addView(stub) })
        return Screen(lifecycle, stub)
    }

    private fun session(device: String? = "Living Room TV", artist: String? = "Streamer", title: String? = "Ranked games"): CastSession {
        val castDevice = mock<CastDevice>()
        whenever(castDevice.friendlyName).thenReturn(device)
        val info = mock<MediaInfo>()
        whenever(info.metadata).thenReturn(MediaMetadata().apply {
            artist?.let { putString(MediaMetadata.KEY_ARTIST, it) }
            title?.let { putString(MediaMetadata.KEY_TITLE, it) }
        })
        val client = mock<RemoteMediaClient>()
        whenever(client.mediaInfo).thenReturn(info)
        return mock<CastSession>().also {
            whenever(it.isConnected).thenReturn(true)
            whenever(it.castDevice).thenReturn(castDevice)
            whenever(it.remoteMediaClient).thenReturn(client)
        }
    }

    // Built before stubbing the manager: Mockito can't stub a mock while stubbing another.
    private fun manager(session: CastSession) = mock<SessionManager>().also {
        whenever(it.currentCastSession).thenReturn(session)
    }

    private fun controller(screen: Screen, manager: () -> SessionManager?, stopCasting: () -> Boolean = { false }) =
        CastStripController(screen.activity, screen.stub, existingManager = manager, stopCasting = stopCasting,
            setUpButton = { _, _ -> })

    private fun text(screen: Screen, id: Int) = screen.strip!!.findViewById<TextView>(id)

    @Test fun `without a Cast session nothing is inflated`() {
        for (manager in listOf<() -> SessionManager?>({ null }, { throw IllegalStateException("Unavailable") }, { mock() })) {
            val screen = screen()
            controller(screen, manager).setAllowed(true)
            screen.lifecycle.start()
            assertNotNull(screen.stub.parent)
            assertEquals(null, screen.strip)
        }
    }

    @Test fun `a session with no player open shows the device and what plays on it`() {
        val screen = screen()
        val manager = manager(session())
        val strip = controller(screen, { manager })
        screen.lifecycle.start()
        // A player is open: the minimized player shows the session instead.
        assertEquals(null, screen.strip)
        strip.setAllowed(true)
        assertTrue(screen.strip!!.isVisible)
        assertEquals("Casting to Living Room TV", text(screen, R.id.castStripDevice).text.toString())
        assertEquals("Streamer · Ranked games", text(screen, R.id.castStripMedia).text.toString())
        strip.setAllowed(false)
        assertFalse(screen.strip!!.isVisible)
    }

    @Test fun `an unnamed device and an idle receiver still read well`() {
        val screen = screen()
        val manager = manager(session(device = " ", artist = null, title = null))
        controller(screen, { manager }).setAllowed(true)
        screen.lifecycle.start()
        assertEquals("Casting", text(screen, R.id.castStripDevice).text.toString())
        assertFalse(text(screen, R.id.castStripMedia).isVisible)
    }

    @Test fun `Stop goes through the playback service, or ends the session when none runs`() {
        for (serviceRuns in listOf(true, false)) {
            val screen = screen()
            val manager = manager(session())
            var stops = 0
            controller(screen, { manager }, stopCasting = { stops++; serviceRuns }).setAllowed(true)
            screen.lifecycle.start()
            screen.strip!!.findViewById<View>(R.id.castStripStop).performClick()
            assertEquals(1, stops)
            verify(manager, times(if (serviceRuns) 0 else 1)).endCurrentSession(true)
            assertFalse(screen.strip!!.isVisible)
        }
    }

    @Test fun `session events update the strip and stopping the screen removes its exact listener`() {
        val screen = screen()
        val manager = mock<SessionManager>()
        controller(screen, { manager }).setAllowed(true)
        screen.lifecycle.start()
        val listener = argumentCaptor<SessionManagerListener<CastSession>>()
        verify(manager).addSessionManagerListener(listener.capture(), eq(CastSession::class.java))
        assertEquals(null, screen.strip)

        val session = session()
        val client = session.remoteMediaClient!!
        whenever(manager.currentCastSession).thenReturn(session)
        listener.firstValue.onSessionResumed(session, false)
        assertTrue(screen.strip!!.isVisible)
        // The second line follows the receiver's media.
        verify(client).registerCallback(any())
        // The TV went away: the session is suspended, no longer connected.
        whenever(session.isConnected).thenReturn(false)
        listener.firstValue.onSessionSuspended(session, 0)
        assertFalse(screen.strip!!.isVisible)
        verify(client).unregisterCallback(any())
        whenever(session.isConnected).thenReturn(true)
        listener.firstValue.onSessionResumed(session, false)
        assertTrue(screen.strip!!.isVisible)
        whenever(manager.currentCastSession).thenReturn(null)
        listener.firstValue.onSessionEnded(session, 0)
        assertFalse(screen.strip!!.isVisible)
        verify(client, times(2)).unregisterCallback(any())

        screen.lifecycle.stop()
        verify(manager).removeSessionManagerListener(listener.firstValue, CastSession::class.java)
        verify(manager, never()).endCurrentSession(any())
    }

    @Test fun `the dialog's Stop casting and Disconnect stop through the playback service`() {
        val screen = screen()
        val owner = mock<Player>()
        var stops = 0
        PlaybackSessionOwner.register(owner, stopCasting = { stops++ })
        try {
            for (button in listOf(android.R.id.button1, android.R.id.button2)) {
                val dialog = CastStripDialogFragment().onCreateControllerDialog(screen.activity, null)
                dialog.create()
                dialog.findViewById<View>(button)!!.performClick()
            }
            // MediaRouter's own buttons would only unselect the route, which hands the stream to the phone.
            assertEquals(2, stops)
        } finally {
            PlaybackSessionOwner.unregister(owner)
        }
    }
}
