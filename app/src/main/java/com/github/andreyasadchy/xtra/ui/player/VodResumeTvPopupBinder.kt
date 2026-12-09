package com.github.andreyasadchy.xtra.ui.player

import android.text.format.DateUtils
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.LayoutPlayerVodResumePopupBinding
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline

/** Binds the focusable Android TV VoD resume prompt inside the player popup host. */
internal class VodResumeTvPopupBinder(
    private val popupBinding: LayoutPlayerVodResumePopupBinding,
    private val targetSeconds: Long,
    private val onAccept: () -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val context get() = popupBinding.root.context
    private val timeoutRunnable = Runnable { onDismiss() }

    fun bind() {
        val colors = PlayerPanelTheme.resolve(context)
        val density = context.resources.displayMetrics.density
        popupBinding.vodResumePopupCard.apply {
            setCardBackgroundColor(colors.panel)
            strokeWidth = density.toInt().coerceAtLeast(1)
            setStrokeColor(colors.panelStroke)
        }
        popupBinding.vodResumePopupTitle.setTextColor(colors.onPanel)
        popupBinding.vodResumePopupMessage.setTextColor(colors.secondaryText)
        popupBinding.vodResumePopupMessage.text = context.getString(
            R.string.vod_resume_prompt_message,
            DateUtils.formatElapsedTime(targetSeconds),
        )
        popupBinding.vodResumeAcceptButton.apply {
            applyTvFocusOutline()
            setOnClickListener {
                cancelTimeout()
                onAccept()
            }
        }
        popupBinding.vodResumeDismissButton.apply {
            applyTvFocusOutline()
            setOnClickListener {
                cancelTimeout()
                onDismiss()
            }
        }
        popupBinding.vodResumeAcceptButton.post {
            popupBinding.vodResumeAcceptButton.requestFocus()
        }
        resetInactivityTimeout()
    }

    fun onRemoteInteraction() {
        resetInactivityTimeout()
    }

    fun dispose() {
        cancelTimeout()
        popupBinding.vodResumeAcceptButton.setOnClickListener(null)
        popupBinding.vodResumeDismissButton.setOnClickListener(null)
    }

    private fun resetInactivityTimeout() {
        popupBinding.root.removeCallbacks(timeoutRunnable)
        popupBinding.root.postDelayed(timeoutRunnable, VodResumePolicy.TV_POPUP_INACTIVITY_TIMEOUT_MS)
    }

    private fun cancelTimeout() {
        popupBinding.root.removeCallbacks(timeoutRunnable)
    }
}
