package com.github.andreyasadchy.xtra.ui.player

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ItemTvChannelSwitcherBinding
import com.github.andreyasadchy.xtra.databinding.LayoutPlayerTvChannelSwitcherPopupBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.common.SpoilerShield
import com.github.andreyasadchy.xtra.ui.common.spoilerSubject
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.prefs

/** Binds the TV in-player Followed Live Channel Switcher popup. */
internal class TvChannelSwitcherBinder(
    private val popupBinding: LayoutPlayerTvChannelSwitcherPopupBinding,
    private val currentChannelId: String?,
    private val currentChannelLogin: String?,
    private val stepDelta: Int,
    private val onChannelSelected: (Stream) -> Unit,
    private val onRetryRequested: () -> Unit,
    private val onDismissRequested: () -> Unit,
    private val onContentChanged: () -> Unit = {},
) {
    private val context get() = popupBinding.root.context
    private val colors = PlayerPanelTheme.resolve(context)

    fun bindLoading() {
        applyTheme()
        popupBinding.channelSwitcherClose.setOnClickListener { onDismissRequested() }
        popupBinding.channelSwitcherRetry.setOnClickListener { onRetryRequested() }
        popupBinding.channelSwitcherProgress.isVisible = true
        popupBinding.channelSwitcherStatusContainer.isVisible = false
        popupBinding.channelSwitcherScroll.isVisible = false
    }

    fun bindChannels(rawStreams: List<Stream>) {
        val streams = TvChannelSwitcherPolicy.prepareChannels(rawStreams)
        popupBinding.channelSwitcherProgress.isVisible = false
        if (streams.isEmpty()) {
            popupBinding.channelSwitcherScroll.isVisible = false
            popupBinding.channelSwitcherStatusContainer.isVisible = true
            popupBinding.channelSwitcherStatusText.text = context.getString(R.string.tv_live_channels_empty)
            popupBinding.channelSwitcherRetry.isVisible = false
            popupBinding.channelSwitcherClose.requestFocus()
            onContentChanged()
            return
        }
        popupBinding.channelSwitcherStatusContainer.isVisible = false
        popupBinding.channelSwitcherScroll.isVisible = true
        popupBinding.channelSwitcherRows.removeAllViews()
        val inflater = LayoutInflater.from(context)
        val prefs = context.prefs()
        val truncate = prefs.getBoolean(C.UI_TRUNCATEVIEWCOUNT, true)
        val rows = ArrayList<View>(streams.size)
        for (stream in streams) {
            val rowBinding = ItemTvChannelSwitcherBinding.inflate(inflater, popupBinding.channelSwitcherRows, false)
            val isCurrent = TvChannelSwitcherPolicy.isCurrentChannel(stream, currentChannelId, currentChannelLogin)
            rowBinding.channelName.text = stream.channelName ?: stream.channelLogin.orEmpty()
            rowBinding.channelName.setTextColor(colors.onPanel)
            val fallbackTitle = stream.title?.takeIf {
                it.isNotBlank() && !SpoilerShield.hidesTitle(prefs, stream.spoilerSubject())
            }
            val subtitle = stream.gameName?.takeIf { it.isNotBlank() }
                ?: fallbackTitle
                ?: ""
            rowBinding.channelMeta.isVisible = subtitle.isNotBlank()
            rowBinding.channelMeta.text = subtitle
            rowBinding.channelMeta.setTextColor(colors.secondaryText)
            val viewerCount = stream.viewerCount
            rowBinding.channelBadge.text = when {
                isCurrent -> context.getString(R.string.tv_live_channels_watching)
                viewerCount != null -> TwitchApiHelper.formatCount(viewerCount, truncate)
                else -> ""
            }
            rowBinding.channelBadge.setTextColor(if (isCurrent) colors.primary else colors.secondaryText)
            rowBinding.root.applyTvFocusOutline()
            rowBinding.root.setOnClickListener {
                if (isCurrent) {
                    onDismissRequested()
                } else {
                    onChannelSelected(stream)
                }
            }
            popupBinding.channelSwitcherRows.addView(rowBinding.root)
            rows.add(rowBinding.root)
        }
        val focusIndex = TvChannelSwitcherPolicy.initialFocusIndex(
            streams = streams,
            currentChannelId = currentChannelId,
            currentChannelLogin = currentChannelLogin,
            stepDelta = stepDelta,
        )
        rows.getOrNull(focusIndex)?.post { rows[focusIndex].requestFocus() }
        onContentChanged()
    }

    fun bindError() {
        popupBinding.channelSwitcherProgress.isVisible = false
        popupBinding.channelSwitcherScroll.isVisible = false
        popupBinding.channelSwitcherStatusContainer.isVisible = true
        popupBinding.channelSwitcherStatusText.text = context.getString(R.string.tv_live_channels_error)
        popupBinding.channelSwitcherRetry.isVisible = true
        popupBinding.channelSwitcherRetry.applyTvFocusOutline()
        popupBinding.channelSwitcherRetry.requestFocus()
        onContentChanged()
    }

    fun dispose() {
        popupBinding.channelSwitcherClose.setOnClickListener(null)
        popupBinding.channelSwitcherRetry.setOnClickListener(null)
        for (i in 0 until popupBinding.channelSwitcherRows.childCount) {
            popupBinding.channelSwitcherRows.getChildAt(i).setOnClickListener(null)
        }
    }

    private fun applyTheme() {
        val density = context.resources.displayMetrics.density
        popupBinding.channelSwitcherCard.apply {
            setCardBackgroundColor(colors.panel)
            strokeWidth = density.toInt().coerceAtLeast(1)
            setStrokeColor(colors.panelStroke)
        }
        popupBinding.channelSwitcherTitle.setTextColor(colors.onPanel)
        popupBinding.channelSwitcherClose.imageTintList = ColorStateList.valueOf(colors.secondaryText)
        popupBinding.channelSwitcherStatusText.setTextColor(colors.secondaryText)
    }
}
