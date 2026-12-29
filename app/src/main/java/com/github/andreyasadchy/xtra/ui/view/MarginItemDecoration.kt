package com.github.andreyasadchy.xtra.ui.view

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MarginItemDecoration(private val sizeDp: Int, private val columnCount: Int) : RecyclerView.ItemDecoration() {

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        with(outRect) {
            val position = parent.getChildAdapterPosition(view)
            if (position >= columnCount) {
                top = sizeDp
            }
            // A full-width row above the grid shifts positions, so ask the grid for the column.
            val cell = view.layoutParams as? GridLayoutManager.LayoutParams
            val lastColumn = if (cell != null) cell.spanIndex + cell.spanSize == columnCount else (position + 1) % columnCount == 0
            if (!lastColumn) {
                right = sizeDp
            }
            bottom = sizeDp
        }
    }
}