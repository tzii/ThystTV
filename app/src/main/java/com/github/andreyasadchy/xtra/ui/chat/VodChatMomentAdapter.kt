package com.github.andreyasadchy.xtra.ui.chat

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.databinding.VodChatMomentItemBinding
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.isTelevision

/** A point in the recording the viewer can jump to. */
internal data class VodChatMoment(val positionMs: Long, val seekMs: Long, val label: String, val text: String?)

/** Rows of search matches and of chat highlights. */
internal class VodChatMomentAdapter(
    private val onClick: (VodChatMoment) -> Unit,
) : ListAdapter<VodChatMoment, VodChatMomentAdapter.Holder>(
    object : DiffUtil.ItemCallback<VodChatMoment>() {
        override fun areItemsTheSame(oldItem: VodChatMoment, newItem: VodChatMoment) = oldItem == newItem
        override fun areContentsTheSame(oldItem: VodChatMoment, newItem: VodChatMoment) = true
    }
) {
    /** Rows that are no longer allowed go now. The list adapter alone keeps them until its diff is done. */
    fun show(rows: List<VodChatMoment>) {
        if (!rows.toHashSet().containsAll(currentList)) submitList(null)
        submitList(rows)
    }

    class Holder(val item: VodChatMomentItemBinding) : RecyclerView.ViewHolder(item.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val holder = Holder(VodChatMomentItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        if (parent.context.isTelevision()) holder.item.root.applyTvFocusOutline()
        holder.item.root.setOnClickListener {
            currentList.getOrNull(holder.bindingAdapterPosition)?.let(onClick)
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.item) {
        val moment = getItem(position)
        momentTime.text = DateUtils.formatElapsedTime(moment.positionMs / 1000)
        momentLabel.text = moment.label
        momentText.text = moment.text
        momentText.isVisible = !moment.text.isNullOrBlank()
    }
}
