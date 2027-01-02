package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.github.andreyasadchy.xtra.util.isTelevision
import com.google.android.material.color.MaterialColors

/** Search of a downloaded chat, inside the chat pane like [MissedChatSheet] and with the same Back rules. */
internal class VodChatSearchSheet(
    private val chat: FragmentChatBinding,
    private val search: VodChatSearch,
    private val registerBack: (OnBackPressedCallback) -> Unit = {},
    /** False in a floating card: it is too small, and its header would cover the query. */
    private val hasRoom: () -> Boolean = { true },
    private val onSeek: (Long) -> Unit,
) {
    private val context: Context = chat.root.context
    private val sheet = chat.vodChatSearchSheet
    private val adapter = VodChatMomentAdapter { moment ->
        // The list can be a second behind playback. A later line must not be a way ahead either.
        if (search.canSeekTo(moment.positionMs)) {
            hideKeyboard()
            onSeek(moment.seekMs)
        }
    }
    val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = close()
    }

    init {
        sheet.root.setBackgroundColor(MaterialColors.getColor(chat.root, com.google.android.material.R.attr.colorSurface))
        sheet.chatSearchResults.layoutManager = LinearLayoutManager(context)
        sheet.chatSearchResults.itemAnimator = null
        sheet.chatSearchResults.adapter = adapter
        sheet.chatSearchResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard()
            }
        })
        if (context.isTelevision()) {
            chat.vodChatSearch.applyTvFocusOutline()
            sheet.chatSearchClose.applyTvFocusOutline()
        }
        sheet.chatSearchQuery.setText(search.state.value.query)
        sheet.chatSearchQuery.doAfterTextChanged { search.setQuery(it?.toString().orEmpty()) }
        sheet.chatSearchQuery.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_SEARCH).also { if (it) hideKeyboard() }
        }
        sheet.chatSearchClose.setOnClickListener { close() }
        chat.vodChatSearch.setOnClickListener { open() }
        // Hiding the sidebar or minimizing the player leaves the chat fragment started.
        val otherSheet = chat.root.onChatHidden
        chat.root.onChatHidden = {
            otherSheet?.invoke()
            close(restoreFocus = false)
        }
        // A recreated view shows the sheet again, unless its chat starts out hidden.
        if (search.isOpen.value) {
            search.isOpen.value = false
            chat.root.post { if (chat.root.isAttachedToWindow && chat.root.isShown && hasRoom()) open(showKeyboard = false) }
        }
    }

    fun open(showKeyboard: Boolean = true) {
        if (!sheet.root.isVisible) {
            // Filters and protection can have changed while it was closed.
            search.refresh()
            render(search.state.value)
            chat.chatContentColumn.visibility = View.INVISIBLE
            sheet.root.isVisible = true
            // The player registers its handler again when restored. The open sheet goes first.
            registerBack(back)
            back.isEnabled = true
            search.isOpen.value = true
        }
        sheet.chatSearchQuery.requestFocus()
        if (showKeyboard) {
            sheet.chatSearchQuery.post {
                context.getSystemService<InputMethodManager>()?.showSoftInput(sheet.chatSearchQuery, 0)
            }
        }
    }

    fun close(restoreFocus: Boolean = true) {
        if (!sheet.root.isVisible) return
        back.isEnabled = false
        back.remove()
        hideKeyboard()
        sheet.root.isVisible = false
        chat.chatContentColumn.isVisible = true
        search.isOpen.value = false
        if (restoreFocus && !chat.vodChatSearch.requestFocus()) chat.recyclerView.requestFocus()
    }

    /** True while the sheet covers the chat and took focus. */
    fun focus(): Boolean = sheet.root.isShown &&
        (sheet.chatSearchResults.takeIf { adapter.itemCount > 0 }?.requestFocus() == true || sheet.chatSearchQuery.requestFocus())

    /** After a seek or a protection change. Draws now, as the next frame must not show later chat. */
    fun onLimitChanged() {
        search.onPositionTick()
        render(search.state.value)
    }

    fun render(state: VodChatSearch.State) {
        adapter.show(state.hits.map { VodChatMoment(it.positionMs, it.positionMs, it.sender, it.text) })
        sheet.chatSearchStatus.text = when {
            state.query.isBlank() -> context.getString(
                if (state.stopsAtPosition) R.string.vod_chat_search_prompt_spoilers else R.string.vod_chat_search_prompt
            )
            state.hits.isEmpty() && state.searching -> context.getString(R.string.vod_chat_search_running)
            state.hits.isEmpty() -> context.getString(
                if (state.stopsAtPosition) R.string.vod_chat_search_none_spoilers else R.string.vod_chat_search_none
            )
            state.hasMore -> context.getString(R.string.vod_chat_search_more, state.hits.size)
            else -> context.resources.getQuantityString(R.plurals.vod_chat_search_count, state.hits.size, state.hits.size)
        }
    }

    private fun hideKeyboard() {
        context.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(sheet.root.windowToken, 0)
    }
}
