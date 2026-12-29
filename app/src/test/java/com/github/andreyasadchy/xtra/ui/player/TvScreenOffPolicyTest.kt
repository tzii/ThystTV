package com.github.andreyasadchy.xtra.ui.player

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvScreenOffPolicyTest {

    @Test
    fun volumeKeysStaySilentAndNeverWakeScreen() {
        assertFalse(TvScreenOffPolicy.shouldWakeForKey(KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(TvScreenOffPolicy.shouldWakeForKey(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertFalse(TvScreenOffPolicy.shouldWakeForKey(KeyEvent.KEYCODE_VOLUME_MUTE))

        for (code in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)) {
            val down = TvScreenOffPolicy.handleKeyEvent(
                isActive = true, wakeKeyCode = 0, keyCode = code, eventAction = KeyEvent.ACTION_DOWN, isCanceled = false,
            )
            assertEquals(TvScreenOffPolicy.KeyAction.PASS_THROUGH, down.action)
            assertEquals(0, down.nextWakeKeyCode)
        }
    }

    @Test
    fun otherRemoteKeysWakeOnDownAndConsumeMatchingUpWithoutTriggeringAction() {
        for (code in listOf(
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MENU,
        )) {
            assertTrue(TvScreenOffPolicy.shouldWakeForKey(code))
            val down = TvScreenOffPolicy.handleKeyEvent(
                isActive = true, wakeKeyCode = 0, keyCode = code, eventAction = KeyEvent.ACTION_DOWN, isCanceled = false,
            )
            assertEquals(TvScreenOffPolicy.KeyAction.WAKE_AND_CONSUME, down.action)
            assertEquals(code, down.nextWakeKeyCode)

            // Trailing UP after waking is consumed and clears wakeKeyCode
            val up = TvScreenOffPolicy.handleKeyEvent(
                isActive = false, wakeKeyCode = down.nextWakeKeyCode, keyCode = code, eventAction = KeyEvent.ACTION_UP, isCanceled = false,
            )
            assertEquals(TvScreenOffPolicy.KeyAction.CONSUME, up.action)
            assertEquals(0, up.nextWakeKeyCode)

            // Subsequent press passes through normally
            val next = TvScreenOffPolicy.handleKeyEvent(
                isActive = false, wakeKeyCode = up.nextWakeKeyCode, keyCode = code, eventAction = KeyEvent.ACTION_DOWN, isCanceled = false,
            )
            assertEquals(TvScreenOffPolicy.KeyAction.PASS_THROUGH, next.action)
        }
    }

    @Test
    fun cancelledWakeKeyClearsWakeState() {
        val decision = TvScreenOffPolicy.handleKeyEvent(
            isActive = false,
            wakeKeyCode = KeyEvent.KEYCODE_BACK,
            keyCode = KeyEvent.KEYCODE_BACK,
            eventAction = KeyEvent.ACTION_DOWN,
            isCanceled = true,
        )
        assertEquals(TvScreenOffPolicy.KeyAction.CONSUME, decision.action)
        assertEquals(0, decision.nextWakeKeyCode)
    }
}
