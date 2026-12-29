package com.github.andreyasadchy.xtra.ui.chat

import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.Spanned
import android.text.style.ImageSpan
import android.widget.TextView
import androidx.core.text.getSpans
import com.github.andreyasadchy.xtra.ui.view.NamePaintImageSpan

/**
 * Shows [text] in a chat row. Emotes only the old text had stop, and the new ones start once the
 * row is on screen, so nothing animates for a message that is gone. A row bound off screen starts
 * when it is attached.
 */
internal fun TextView.setRowText(text: CharSequence, animate: Boolean) {
    val previous = rowAnimations()
    this.text = text
    val current = rowAnimations()
    previous.forEach { old -> if (current.none { it === old }) old.stop() }
    if (animate && isAttachedToWindow) current.forEach(Animatable::startIfStopped)
}

/** Starts or stops every animated emote, badge and name paint in a chat row. */
internal fun TextView.setRowAnimating(running: Boolean) {
    rowAnimations().forEach { if (running) it.startIfStopped() else it.stop() }
}

private fun Animatable.startIfStopped() {
    if (!isRunning) start()
}

private fun TextView.rowAnimations(): List<Animatable> {
    val text = text as? Spanned ?: return emptyList()
    return buildList {
        fun add(drawable: Drawable?) {
            if (drawable is Animatable) {
                add(drawable as Animatable)
            } else if (drawable is LayerDrawable) {
                for (i in 0 until drawable.numberOfLayers) (drawable.getDrawable(i) as? Animatable)?.let { add(it) }
            }
        }
        text.getSpans<ImageSpan>().forEach { add(it.drawable) }
        text.getSpans<NamePaintImageSpan>().forEach { add(it.drawable) }
    }
}
