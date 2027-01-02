package com.github.andreyasadchy.xtra.ui.multistream

import android.view.KeyEvent

/**
 * Pure Android TV remote key policy for Multi-Stream Split View.
 *
 * Keeps remote navigation predictable across 2-stream and 4-stream tiles without ever trapping Back:
 * - OK/Enter on a populated tile switches audio & chat focus (handled via View click).
 * - Menu key opens the Tile Actions dialog for the focused tile (or active slot).
 * - Info key toggles overlay controls visibility.
 * - Mute key toggles mute-all.
 * - Back cancels swap mode if active, closes chat pane if chat holds focus, or exits cleanly.
 */
internal object MultiStreamTvPolicy {

    enum class RemoteAction {
        NONE,
        OPEN_TILE_MENU,
        TOGGLE_OVERLAYS,
        TOGGLE_MUTE_ALL,
        CANCEL_SWAP,
        CLOSE_CHAT_AND_FOCUS_TILE,
        EXIT_MULTI_STREAM,
    }

    fun handleKeyDown(
        keyCode: Int,
        repeatCount: Int,
        isSwapActive: Boolean,
        isChatVisible: Boolean,
        isChatFocused: Boolean,
    ): RemoteAction {
        if (repeatCount > 0) return RemoteAction.NONE
        return when (keyCode) {
            KeyEvent.KEYCODE_MENU -> RemoteAction.OPEN_TILE_MENU
            KeyEvent.KEYCODE_INFO -> RemoteAction.TOGGLE_OVERLAYS
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            -> RemoteAction.TOGGLE_MUTE_ALL
            KeyEvent.KEYCODE_BACK -> when {
                isSwapActive -> RemoteAction.CANCEL_SWAP
                isChatVisible && isChatFocused -> RemoteAction.CLOSE_CHAT_AND_FOCUS_TILE
                else -> RemoteAction.EXIT_MULTI_STREAM
            }
            else -> RemoteAction.NONE
        }
    }
}
