package com.github.andreyasadchy.xtra.ui.main

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.player.PlayerFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.UseConstructor
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class TvScreenOffOverlayTest {

    private fun createTvActivityWithPlayer(): Triple<MainActivity, FrameLayout, PlayerFragment> {
        val hostActivity = Robolectric.buildActivity(Activity::class.java).create().get()
        hostActivity.setTheme(R.style.BaseDarkTheme)

        val baseContext = RuntimeEnvironment.getApplication()
        val tvConfigContext = baseContext.createConfigurationContext(
            Configuration(baseContext.resources.configuration).apply {
                uiMode = Configuration.UI_MODE_TYPE_TELEVISION
            },
        )
        val tvContext = ContextThemeWrapper(tvConfigContext, R.style.BaseDarkTheme)
        val contentRoot = FrameLayout(tvContext).apply { id = android.R.id.content }
        val player = mock<PlayerFragment>()
        whenever(player.isRemotePlayback()).thenReturn(false)
        whenever(player.dispatchTvKeyEvent(any())).thenReturn(false)

        val activity = mock<MainActivity>(
            defaultAnswer = Mockito.CALLS_REAL_METHODS,
            useConstructor = UseConstructor.parameterless(),
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            activity,
            "attachBaseContext",
            ReflectionHelpers.ClassParameter.from(Context::class.java, tvContext),
        )
        ReflectionHelpers.setField(activity, "mWindow", hostActivity.window)
        ReflectionHelpers.setField(activity, "playerFragment", player)
        doReturn(false).whenever(activity).isFinishing
        doReturn(false).whenever(activity).isDestroyed
        doReturn(contentRoot).whenever(activity).findViewById<View>(android.R.id.content)

        return Triple(activity, contentRoot, player)
    }

    @Test
    fun `enterTvScreenOff attaches black overlay to activity content, passes volume keys, wakes on other keys, and tears down cleanly`() {
        val (activity, contentRoot, player) = createTvActivityWithPlayer()

        activity.enterTvScreenOff()

        assertTrue(activity.isTvScreenOffActive())
        assertEquals("Blackout overlay must attach to android.R.id.content", 1, contentRoot.childCount)
        val overlay = contentRoot.getChildAt(0)
        assertNotNull(overlay)
        assertSame(contentRoot, overlay.parent)
        assertEquals(View.VISIBLE, overlay.visibility)
        assertEquals(Color.BLACK, (overlay.background as? ColorDrawable)?.color)
        verify(player, times(1)).hideControllerImmediateForScreenOff()
        verify(player, times(1)).setTvScreenOffVideoDisabled(true)

        // Volume keys adjust sound silently without waking or dismissing the overlay.
        for (code in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)) {
            assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            assertTrue("Volume key $code must keep TV screen off active", activity.isTvScreenOffActive())
            assertEquals(View.VISIBLE, overlay.visibility)
        }

        // Non-volume wake key DOWN wakes and consumes, hiding overlay and re-enabling video.
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertFalse(activity.isTvScreenOffActive())
        assertEquals(View.GONE, overlay.visibility)
        assertEquals(0f, overlay.alpha, 0.001f)
        verify(player, times(1)).setTvScreenOffVideoDisabled(false)

        // Matching trailing UP of the wake key is consumed without triggering a player action.
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))

        // Re-entering reuses the same attached overlay without duplicating children.
        activity.enterTvScreenOff()
        assertEquals(1, contentRoot.childCount)
        assertTrue(activity.isTvScreenOffActive())
        assertEquals(View.VISIBLE, overlay.visibility)

        // Touch event also dismisses cleanly.
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        try {
            assertTrue(activity.dispatchTouchEvent(down))
        } finally {
            down.recycle()
        }
        assertFalse(activity.isTvScreenOffActive())
        assertEquals(View.GONE, overlay.visibility)
        verify(player, times(2)).setTvScreenOffVideoDisabled(false)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
