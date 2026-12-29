package com.github.andreyasadchy.xtra.ui.player

import android.view.KeyEvent

/**
 * Pure key-handling policy for Android TV "Screen Off" audio mode.
 *
 * Volume keys adjust audio silently without waking the screen; any other remote key wakes the
 * screen cleanly while consuming both its DOWN and matching UP events so it cannot accidentally
 * trigger a player action or Back navigation.
 */
internal object TvScreenOffPolicy {
    enum class KeyAction {
        /** Let Android handle the key normally (e.g. volume up/down/mute while blacked out). */
        PASS_THROUGH,
        /** Wake from screen-off and consume this event. */
        WAKE_AND_CONSUME,
        /** Consume the event without waking or dispatching (e.g. trailing UP of wake key). */
        CONSUME,
    }

    data class KeyDecision(
        val action: KeyAction,
        val nextWakeKeyCode: Int,
    )

    fun shouldWakeForKey(keyCode: Int): Boolean =
        keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            keyCode != KeyEvent.KEYCODE_VOLUME_MUTE

    fun handleKeyEvent(
        isActive: Boolean,
        wakeKeyCode: Int,
        keyCode: Int,
        eventAction: Int,
        isCanceled: Boolean,
    ): KeyDecision {
        if (isActive) {
            if (!shouldWakeForKey(keyCode)) {
                return KeyDecision(KeyAction.PASS_THROUGH, wakeKeyCode)
            }
            return if (eventAction == KeyEvent.ACTION_DOWN) {
                KeyDecision(KeyAction.WAKE_AND_CONSUME, keyCode)
            } else {
                KeyDecision(KeyAction.CONSUME, wakeKeyCode)
            }
        }
        if (wakeKeyCode != 0 && keyCode == wakeKeyCode) {
            val next = if (eventAction == KeyEvent.ACTION_UP || isCanceled) 0 else wakeKeyCode
            return KeyDecision(KeyAction.CONSUME, next)
        }
        return KeyDecision(KeyAction.PASS_THROUGH, wakeKeyCode)
    }
}
