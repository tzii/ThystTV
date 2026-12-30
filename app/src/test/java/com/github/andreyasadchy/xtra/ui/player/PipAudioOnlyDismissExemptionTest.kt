package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.UseConstructor
import org.mockito.kotlin.any
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PipAudioOnlyDismissExemptionTest {

    private fun setupFragment(): Triple<Media3Fragment, MainActivity, () -> Unit> {
        val context = RuntimeEnvironment.getApplication()
        context.prefs().edit {
            clear()
            putBoolean(C.PLAYER_BACKGROUND_AUDIO_PIP_CLOSED, false)
        }
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(powerManager).setIsInteractive(true)

        val activity = mock<MainActivity>()
        whenever(activity.isChangingConfigurations).thenReturn(false)
        whenever(activity.isInPictureInPictureMode).thenReturn(true)
        doNothing().whenever(activity).closePlayerOnPipDismiss(any())
        whenever(activity.moveTaskToBack(any())).thenReturn(true)

        var qualities: List<VideoQuality>? = null
        val vm = mock<PlayerViewModel>()
        whenever(vm.started).thenReturn(true)
        whenever(vm.qualities).thenAnswer { qualities }

        val fragment = mock<Media3Fragment>(
            defaultAnswer = Mockito.CALLS_REAL_METHODS,
            useConstructor = UseConstructor.parameterless(),
        )
        ReflectionHelpers.setField(fragment, "viewModel\$delegate", lazyOf(vm))
        doReturn(activity).whenever(fragment).activity
        doReturn(context).whenever(fragment).context
        doReturn(false).whenever(fragment).isRemotePlayback()
        return Triple(fragment, activity) {
            qualities = listOf(VideoQuality("Audio only", null, "https://example.test/audio.m3u8"))
        }
    }

    @Test
    fun `immediate PiP Audio only exempts player from PiP dismissal teardown`() {
        val (fragment, activity, loadQualities) = setupFragment()
        loadQualities()
        ReflectionHelpers.setField(fragment, "acceptedStart", true)

        assertTrue(fragment.startAudioOnly())
        val dismissed = ReflectionHelpers.callInstanceMethod<Boolean>(
            fragment,
            "dismissPlayerIfPipClosed",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )

        assertFalse("Explicit PiP Audio only must not trigger PiP dismissal teardown", dismissed)
        verify(activity, never()).closePlayerOnPipDismiss(any())

        // After returning to foreground (resetting the one-shot exemption), normal PiP dismissal closes again.
        ReflectionHelpers.setField(fragment, "explicitAudioOnlyFromPip", false)
        val dismissedLater = ReflectionHelpers.callInstanceMethod<Boolean>(
            fragment,
            "dismissPlayerIfPipClosed",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertTrue(dismissedLater)
        verify(activity, times(1)).closePlayerOnPipDismiss(fragment)
    }

    @Test
    fun `deferred PiP Audio only during loading exempts player once qualities arrive and task moves to back`() {
        val (fragment, activity, loadQualities) = setupFragment()
        // Qualities not loaded yet -> first tap defers Audio only and keeps task in PiP.
        ReflectionHelpers.setField(fragment, "acceptedStart", false)

        assertFalse(fragment.startAudioOnly())
        assertTrue(ReflectionHelpers.getField<Boolean>(fragment, "audioOnlyPending"))

        // Qualities arrive and start is accepted -> applyPendingAudioOnly() switches to Audio only and moves task back.
        loadQualities()
        ReflectionHelpers.setField(fragment, "acceptedStart", true)
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "applyPendingAudioOnly")

        verify(activity, times(1)).moveTaskToBack(false)
        val dismissed = ReflectionHelpers.callInstanceMethod<Boolean>(
            fragment,
            "dismissPlayerIfPipClosed",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        assertFalse("Deferred PiP Audio only must not trigger PiP dismissal teardown", dismissed)
        verify(activity, never()).closePlayerOnPipDismiss(any())
    }
}
