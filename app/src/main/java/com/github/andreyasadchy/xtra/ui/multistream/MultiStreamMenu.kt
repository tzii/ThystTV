package com.github.andreyasadchy.xtra.ui.multistream

import androidx.appcompat.widget.Toolbar
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.main.MainActivity

/** Shows the Multi-Stream action in the Following toolbar (phone, foldable, tablet, and TV). */
fun Toolbar.setUpMultiStreamItem(activity: MainActivity) {
    val item = menu.findItem(R.id.multiStream) ?: return
    item.isVisible = true
    item.setOnMenuItemClickListener {
        activity.openMultiStream(initialStream = null)
        true
    }
}
