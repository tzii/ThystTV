package com.github.andreyasadchy.xtra.ui.following.videos

import android.content.Context
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.Menu
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.target
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ViewContinueWatchingCardBinding
import com.github.andreyasadchy.xtra.databinding.ViewContinueWatchingRowBinding
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.ContinueWatchingItem
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldCards
import com.github.andreyasadchy.xtra.ui.common.showSpoilerPlaceholder
import com.github.andreyasadchy.xtra.ui.common.spoilerSubject
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import kotlin.math.abs

/** The row above the videos: one full-width list item, or none while there is nothing to continue. */
internal class ContinueWatchingRowAdapter(
    resume: (Video) -> Unit,
    dismiss: (Long) -> Unit,
) : RecyclerView.Adapter<ContinueWatchingRowAdapter.RowHolder>() {

    val cards = ContinueWatchingAdapter(resume, dismiss)
    private var shown = false
    private var savedScroll: Parcelable? = null

    fun submit(items: List<ContinueWatchingItem>) {
        cards.submitList(items)
        if (items.isNotEmpty() == shown) return
        shown = items.isNotEmpty()
        if (shown) notifyItemInserted(0) else notifyItemRemoved(0)
    }

    override fun getItemCount() = if (shown) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        RowHolder(ViewContinueWatchingRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        with(holder.binding.continueWatchingCards) {
            adapter = cards
            savedScroll?.let { layoutManager?.onRestoreInstanceState(it) }
        }
    }

    override fun onViewRecycled(holder: RowHolder) {
        with(holder.binding.continueWatchingCards) {
            savedScroll = layoutManager?.onSaveInstanceState()
            adapter = null
        }
    }

    class RowHolder(val binding: ViewContinueWatchingRowBinding) : RecyclerView.ViewHolder(binding.root) {
        init {
            with(binding.continueWatchingCards) {
                // Progress updates rebind cards during playback; fading them would flicker.
                itemAnimator = null
                addOnItemTouchListener(KeepHorizontalSwipes(context))
            }
        }
    }
}

/** Swipes along the row scroll it instead of switching tabs, until it has nothing left to scroll. */
private class KeepHorizontalSwipes(context: Context) : RecyclerView.SimpleOnItemTouchListener() {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f

    override fun onInterceptTouchEvent(row: RecyclerView, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                row.parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - startX
                val dy = event.y - startY
                if (row.scrollState != RecyclerView.SCROLL_STATE_DRAGGING && maxOf(abs(dx), abs(dy)) > touchSlop) {
                    val scrollsRow = abs(dx) > abs(dy) && row.canScrollHorizontally(if (dx > 0) -1 else 1)
                    row.parent.requestDisallowInterceptTouchEvent(scrollsRow)
                }
            }
        }
        return false
    }
}

internal class ContinueWatchingAdapter(
    private val resume: (Video) -> Unit,
    private val dismiss: (Long) -> Unit,
) : ListAdapter<ContinueWatchingItem, ContinueWatchingAdapter.CardHolder>(
    object : DiffUtil.ItemCallback<ContinueWatchingItem>() {
        override fun areItemsTheSame(oldItem: ContinueWatchingItem, newItem: ContinueWatchingItem) =
            oldItem.videoId == newItem.videoId

        // Positions move every two seconds during playback; only rebind for what a card shows.
        override fun areContentsTheSame(oldItem: ContinueWatchingItem, newItem: ContinueWatchingItem) =
            oldItem.video.title == newItem.video.title &&
                oldItem.video.thumbnailURL == newItem.video.thumbnailURL &&
                oldItem.video.gameId == newItem.video.gameId &&
                oldItem.hideProgress == newItem.hideProgress &&
                oldItem.progressPercent == newItem.progressPercent &&
                oldItem.remainingMinutes == newItem.remainingMinutes
    }) {

    private val spoilerShield = SpoilerShieldCards(this)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        spoilerShield.attach(recyclerView)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        spoilerShield.detach()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        CardHolder(ViewContinueWatchingCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: CardHolder, position: Int) = holder.bind(getItem(position))

    inner class CardHolder(private val binding: ViewContinueWatchingCardBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ContinueWatchingItem) = with(binding) {
            val context = root.context
            val video = item.video
            root.updateLayoutParams { width = context.resources.getDimensionPixelSize(R.dimen.continue_watching_card_width) }
            root.setOnClickListener { resume(video) }
            ViewCompat.replaceAccessibilityAction(root, AccessibilityActionCompat.ACTION_CLICK, context.getString(R.string.resume), null)

            val subject = video.spoilerSubject()
            val spoilers = spoilerShield.presentation(context, subject, showsThumbnail = true)
            spoilerShield.bindReveal(spoilerReveal, subject, spoilers) { bindingAdapterPosition }
            if (spoilers.hideThumbnail) {
                thumbnail.showSpoilerPlaceholder()
            } else {
                context.imageLoader.enqueue(
                    ImageRequest.Builder(context).apply {
                        data(video.thumbnail)
                        diskCachePolicy(CachePolicy.DISABLED)
                        crossfade(true)
                        target(thumbnail)
                    }.build()
                )
            }
            title.text = if (spoilers.hideTitle) context.getString(R.string.spoiler_shield_title_hidden) else video.title?.trim()
            username.text = channelName(context, video)

            // How far along a VoD is gives away its length.
            val hideProgress = item.hideProgress || spoilers.hidesAnything
            val percent = item.progressPercent.takeUnless { hideProgress }
            progressBar.isVisible = percent != null
            progressBar.progress = percent ?: 0
            val minutes = item.remainingMinutes.takeUnless { hideProgress }
            remaining.isInvisible = minutes == null
            remaining.text = minutes?.let {
                context.getString(R.string.remaining_time, TwitchApiHelper.getDurationFromSeconds(context, (it * 60L).toString()))
            }

            options.setOnClickListener { anchor ->
                PopupMenu(context, anchor).apply {
                    menu.add(Menu.NONE, R.id.dismissContinueWatching, 0, R.string.continue_watching_remove)
                    if (spoilerShield.hasActions(subject)) {
                        menu.add(Menu.NONE, R.id.spoilerShield, 1, R.string.spoiler_shield)
                    }
                    setOnMenuItemClickListener {
                        when (it.itemId) {
                            R.id.dismissContinueWatching -> dismiss(item.videoId)
                            R.id.spoilerShield -> spoilerShield.showActions(context, subject)
                        }
                        true
                    }
                    show()
                }
            }
        }

        private fun channelName(context: Context, video: Video): String? {
            val name = video.channelName ?: return video.channelLogin
            val login = video.channelLogin?.takeUnless { it.equals(name, true) } ?: return name
            return when (context.prefs().getString(C.UI_NAME_DISPLAY, "0")) {
                "0" -> "$name($login)"
                "1" -> name
                else -> login
            }
        }
    }
}

/** Rounded up, so the last minute doesn't read as nothing left. */
private val ContinueWatchingItem.remainingMinutes: Long?
    get() = remainingSeconds?.let { (it + 59L) / 60L }
