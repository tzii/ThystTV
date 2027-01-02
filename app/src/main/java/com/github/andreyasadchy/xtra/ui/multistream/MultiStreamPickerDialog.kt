package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogMultiStreamPickerBinding
import com.github.andreyasadchy.xtra.databinding.ItemMultiStreamPickerHeaderBinding
import com.github.andreyasadchy.xtra.databinding.ItemMultiStreamPickerStreamBinding
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * In-view stream picker for adding or replacing a Multi-Stream slot from followed live channels,
 * popular live streams (fallback when signed out), or live channel search.
 *
 * Works seamlessly with both touch and Android TV D-pad navigation, and respects Spoiler Shield.
 */
internal class MultiStreamPickerDialog(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val viewModel: MultiStreamViewModel,
    private val targetSlotIndex: Int?,
    private val onStreamPicked: (Stream, Int?) -> Unit,
    private val onDismissed: () -> Unit,
) {
    private var dialog: AlertDialog? = null
    private var observeJob: Job? = null

    fun show() {
        val binding = DialogMultiStreamPickerBinding.inflate(LayoutInflater.from(context))
        val isTv = context.isTelevision()
        val adapter = PickerAdapter(
            isTv = isTv,
            onStreamClick = { stream ->
                onStreamPicked(stream, targetSlotIndex)
                dismiss()
            },
        )

        binding.pickerRecycler.layoutManager = LinearLayoutManager(context)
        binding.pickerRecycler.adapter = adapter

        binding.pickerSearchInput.doAfterTextChanged { editable ->
            val query = editable?.toString().orEmpty()
            binding.pickerSearchClear.isVisible = query.isNotEmpty()
            viewModel.searchLiveStreams(query)
        }
        binding.pickerSearchClear.setOnClickListener {
            binding.pickerSearchInput.setText("")
        }
        binding.pickerRetryButton.setOnClickListener {
            val query = binding.pickerSearchInput.text?.toString().orEmpty().trim()
            if (query.isNotEmpty()) {
                viewModel.searchLiveStreams(query, debounceMs = 0L)
            } else {
                viewModel.loadPickerStreams(forceRefresh = true)
            }
        }
        if (isTv) {
            binding.pickerRetryButton.applyTvFocusOutline()
        }

        val titleRes = if (targetSlotIndex != null) {
            context.getString(R.string.multi_stream_pick_for_slot, targetSlotIndex + 1)
        } else {
            context.getString(R.string.multi_stream_add_stream)
        }

        val alert = context.getAlertDialogBuilder()
            .setTitle(titleRes)
            .setView(binding.root)
            .setNegativeButton(R.string.close, null)
            .create()

        alert.setOnDismissListener {
            observeJob?.cancel()
            observeJob = null
            binding.pickerRecycler.adapter = null
            dialog = null
            onDismissed()
        }

        dialog = alert
        alert.show()
        viewModel.loadPickerStreams()

        observeJob = lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    viewModel.uiState,
                    viewModel.followedLiveState,
                    viewModel.popularLiveState,
                    viewModel.searchState,
                ) { uiState, followed, popular, search ->
                    PickerSnapshot(uiState, followed, popular, search)
                }.collect { snap ->
                    val activeKeys = snap.uiState.visibleSlots
                        .mapNotNull { it.stream?.channelIdentityKey() }
                        .toSet()
                    val query = binding.pickerSearchInput.text?.toString().orEmpty().trim()
                    val rows = buildList {
                        if (query.isNotEmpty()) {
                            when (val s = snap.search) {
                                is PickerLoadState.Loaded -> {
                                    s.streams.forEach { stream ->
                                        add(PickerRow.StreamItem(stream, stream.channelIdentityKey() in activeKeys))
                                    }
                                }
                                else -> Unit
                            }
                        } else {
                            val followedList = (snap.followed as? PickerLoadState.Loaded)?.streams.orEmpty()
                            val popularList = (snap.popular as? PickerLoadState.Loaded)?.streams.orEmpty()
                            val followedKeys = followedList.map { it.channelIdentityKey() }.toSet()

                            if (followedList.isNotEmpty()) {
                                add(PickerRow.SectionHeader(context.getString(R.string.multi_stream_picker_followed)))
                                followedList.forEach { stream ->
                                    add(PickerRow.StreamItem(stream, stream.channelIdentityKey() in activeKeys))
                                }
                            }
                            val extraPopular = popularList.filter { it.channelIdentityKey() !in followedKeys }
                            if (extraPopular.isNotEmpty()) {
                                add(PickerRow.SectionHeader(context.getString(R.string.multi_stream_picker_popular)))
                                extraPopular.forEach { stream ->
                                    add(PickerRow.StreamItem(stream, stream.channelIdentityKey() in activeKeys))
                                }
                            }
                        }
                    }

                    val isLoading = if (query.isNotEmpty()) {
                        snap.search is PickerLoadState.Loading
                    } else {
                        snap.followed is PickerLoadState.Loading && rows.isEmpty()
                    }
                    val isError = if (query.isNotEmpty()) {
                        snap.search is PickerLoadState.Error
                    } else {
                        snap.followed is PickerLoadState.Error && snap.popular is PickerLoadState.Error && rows.isEmpty()
                    }

                    binding.pickerProgress.isVisible = isLoading
                    binding.pickerEmptyContainer.isVisible = !isLoading && rows.isEmpty()
                    binding.pickerRecycler.isVisible = rows.isNotEmpty()
                    binding.pickerRetryButton.isVisible = isError
                    binding.pickerEmptyText.text = when {
                        isError -> context.getString(R.string.multi_stream_picker_error)
                        query.isNotEmpty() -> context.getString(R.string.multi_stream_picker_no_results)
                        else -> context.getString(R.string.multi_stream_picker_empty)
                    }
                    adapter.submit(rows)
                }
            }
        }
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private data class PickerSnapshot(
        val uiState: MultiStreamUiState,
        val followed: PickerLoadState,
        val popular: PickerLoadState,
        val search: PickerLoadState,
    )

    private sealed interface PickerRow {
        data class SectionHeader(val title: String) : PickerRow
        data class StreamItem(val stream: Stream, val alreadyActive: Boolean) : PickerRow
    }

    private class PickerAdapter(
        private val isTv: Boolean,
        private val onStreamClick: (Stream) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var items: List<PickerRow> = emptyList()

        fun submit(rows: List<PickerRow>) {
            items = rows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is PickerRow.SectionHeader -> TYPE_HEADER
            is PickerRow.StreamItem -> TYPE_STREAM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderVH(ItemMultiStreamPickerHeaderBinding.inflate(inflater, parent, false))
            } else {
                StreamVH(ItemMultiStreamPickerStreamBinding.inflate(inflater, parent, false), isTv, onStreamClick)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = items[position]) {
                is PickerRow.SectionHeader -> (holder as HeaderVH).bind(row.title)
                is PickerRow.StreamItem -> (holder as StreamVH).bind(row.stream, row.alreadyActive)
            }
        }

        private class HeaderVH(
            private val binding: ItemMultiStreamPickerHeaderBinding,
        ) : RecyclerView.ViewHolder(binding.root) {
            fun bind(title: String) {
                binding.pickerSectionTitle.text = title
            }
        }

        private class StreamVH(
            private val binding: ItemMultiStreamPickerStreamBinding,
            isTv: Boolean,
            private val onStreamClick: (Stream) -> Unit,
        ) : RecyclerView.ViewHolder(binding.root) {

            init {
                if (isTv) binding.root.applyTvFocusOutline()
            }

            fun bind(stream: Stream, alreadyActive: Boolean) {
                val context = binding.root.context
                val prefs = context.prefs()
                val masked = MultiStreamSpoilerPolicy.maskStream(stream, prefs)
                val truncate = prefs.getBoolean(C.UI_TRUNCATEVIEWCOUNT, true)

                binding.pickerChannelName.text = masked.channelName
                val metaParts = buildList {
                    masked.category?.let { add(it) }
                    masked.viewerCount?.let {
                        add(context.getString(R.string.multi_stream_viewers_format, TwitchApiHelper.formatCount(it, truncate)))
                    }
                    if (masked.isShielded) {
                        add(context.getString(R.string.spoiler_shield_title_hidden))
                    }
                }
                binding.pickerChannelMeta.text = metaParts.joinToString(" · ")
                binding.pickerChannelMeta.isVisible = metaParts.isNotEmpty()

                binding.pickerStreamTitle.text = masked.title.orEmpty()
                binding.pickerStreamTitle.isVisible = !masked.title.isNullOrBlank()

                binding.pickerActiveBadge.isVisible = alreadyActive

                if (masked.hideThumbnail || stream.channelImage.isNullOrBlank()) {
                    binding.pickerAvatar.setImageResource(R.drawable.ic_live_dot)
                } else {
                    binding.pickerAvatar.load(stream.channelImage) {
                        crossfade(true)
                        transformations(CircleCropTransformation())
                    }
                }

                binding.root.setOnClickListener { onStreamClick(stream) }
            }
        }

        private companion object {
            const val TYPE_HEADER = 0
            const val TYPE_STREAM = 1
        }
    }
}
