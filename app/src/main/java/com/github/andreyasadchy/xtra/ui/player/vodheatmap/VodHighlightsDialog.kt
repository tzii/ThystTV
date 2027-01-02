package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogVodChatHighlightsBinding
import com.github.andreyasadchy.xtra.ui.chat.VodChatMoment
import com.github.andreyasadchy.xtra.ui.chat.VodChatMomentAdapter
import com.github.andreyasadchy.xtra.ui.player.PlayerFragment
import com.github.andreyasadchy.xtra.util.isTelevision
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * The busiest moments of a recording's chat. It asks the player for them each time it starts and
 * keeps none in its arguments, so a restored dialog can't show what Spoiler Shield now hides.
 */
class VodHighlightsDialog : BottomSheetDialogFragment() {
    private var binding: DialogVodChatHighlightsBinding? = null
    private val player get() = parentFragment as? PlayerFragment

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        DialogVodChatHighlightsBinding.inflate(inflater, container, false).also { binding = it }.root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        BottomSheetBehavior.from(view.parent as View).apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onStart() {
        super.onStart()
        val binding = binding ?: return
        val peaks = player?.vodChatPeaks()
        if (peaks == null) {
            dismissAllowingStateLoss()
            return
        }
        val adapter = VodChatMomentAdapter { moment ->
            player?.seekToVodChatHighlight(moment.seekMs)
            dismiss()
        }
        binding.highlightsList.layoutManager = LinearLayoutManager(requireContext())
        binding.highlightsList.adapter = adapter
        binding.highlightsEmpty.isVisible = peaks.isEmpty()
        adapter.submitList(peaks.map { peak ->
            VodChatMoment(
                positionMs = peak.positionMs,
                seekMs = peak.seekMs,
                label = resources.getQuantityString(R.plurals.vod_chat_highlight_messages, peak.messages, peak.messages, peak.intensityPercent),
                text = peak.sample?.let { "${peak.sender}: $it" },
            )
        })
        if (requireContext().isTelevision()) {
            binding.highlightsList.doOnLayout { it.requestFocus() }
        }
    }

    override fun onDestroyView() {
        binding?.highlightsList?.adapter = null
        binding = null
        super.onDestroyView()
    }
}
