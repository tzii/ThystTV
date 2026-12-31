package com.github.andreyasadchy.xtra.ui.chat

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.databinding.MissedChatItemBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.isTelevision
import com.google.android.material.color.MaterialColors

/** Stays inside the chat pane, including in tabletop and book layouts. */
internal class MissedChatSheet(
    private val chat: FragmentChatBinding,
    private val registerBack: (OnBackPressedCallback) -> Unit = {},
) {
    private val sheet = chat.missedSheet
    private val adapter = MatchesAdapter()
    private var entries = emptyList<MissedChat.Match>()
    val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = close()
    }

    init {
        // Floating chat has a transparent host. Cover its video and any active poll while reading.
        sheet.root.setBackgroundColor(MaterialColors.getColor(chat.root, com.google.android.material.R.attr.colorSurface))
        sheet.matches.layoutManager = LinearLayoutManager(chat.root.context)
        sheet.matches.itemAnimator = null
        sheet.matches.adapter = adapter
        if (chat.root.context.isTelevision()) {
            chat.missed.applyTvFocusOutline()
            sheet.close.applyTvFocusOutline()
        }
        // Hiding the sidebar or minimizing the player leaves the chat fragment started.
        chat.root.onChatHidden = { close(restoreFocus = false) }
        chat.missed.setOnClickListener {
            adapter.update(entries)
            chat.chatContentColumn.visibility = View.INVISIBLE
            sheet.root.isVisible = true
            // The player registers its handler again when restored. The open sheet goes first.
            registerBack(back)
            back.isEnabled = true
            sheet.close.requestFocus()
        }
        sheet.close.setOnClickListener { close() }
    }

    fun close(restoreFocus: Boolean = true) {
        if (!sheet.root.isVisible) return
        back.isEnabled = false
        back.remove()
        sheet.root.isVisible = false
        chat.chatContentColumn.isVisible = true
        adapter.update(emptyList())
        if (restoreFocus) {
            if (entries.isNotEmpty()) chat.missed.requestFocus() else chat.recyclerView.requestFocus()
        }
    }

    fun update(matches: List<MissedChat.Match>) {
        if (entries.size != matches.size) {
            val count = matches.size
            val label = chat.root.context.getString(R.string.chat_missed, count)
            chat.missed.text = label
            chat.missed.isVisible = count > 0
            sheet.title.text = label
            sheet.empty.isVisible = count == 0
            if (count == 0 && sheet.root.isVisible) sheet.close.requestFocus()
        }
        entries = matches
        if (sheet.root.isVisible) adapter.update(matches)
    }

    private class Holder(val item: MissedChatItemBinding) : RecyclerView.ViewHolder(item.root) {
        init {
            if (item.root.context.isTelevision()) item.root.applyTvFocusOutline()
        }
    }

    private class MatchesAdapter : RecyclerView.Adapter<Holder>() {
        private var items = emptyList<MissedChat.Match>()
        private val expanded = mutableSetOf<Any>()

        private val ChatMessage.key: Any get() = id?.takeIf(String::isNotBlank) ?: this
        private val ChatMessage.sender get() = userName?.takeIf(String::isNotBlank) ?: userLogin.orEmpty()

        fun update(next: List<MissedChat.Match>) {
            if (items == next) return
            val old = items
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = next.size
                override fun areItemsTheSame(i: Int, j: Int) = old[i].row.key == next[j].row.key
                override fun areContentsTheSame(i: Int, j: Int) = old[i] == next[j]
            }, false)
            items = next
            if (expanded.isNotEmpty()) expanded.retainAll(next.map { it.row.key }.toSet())
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(MissedChatItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.item) {
            val match = items[position]
            val key = match.row.key
            sender.text = match.row.sender
            body.text = match.row.message
            fun showContext() {
                before.contextLine(match.before.takeIf { key in expanded })
                after.contextLine(match.after.takeIf { key in expanded })
            }
            showContext()
            root.setOnClickListener {
                if (!expanded.add(key)) expanded.remove(key)
                showContext()
            }
        }

        private fun TextView.contextLine(row: ChatMessage?) {
            isVisible = row != null
            text = row?.let { "${it.sender}: ${it.message}" }
        }
    }
}
