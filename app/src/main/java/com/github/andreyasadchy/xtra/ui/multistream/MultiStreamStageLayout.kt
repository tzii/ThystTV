package com.github.andreyasadchy.xtra.ui.multistream

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Custom [ViewGroup] that places 2 or 4 [MultiStreamTileView] children using
 * [MultiStreamLayoutPolicy.computeTileBounds].
 *
 * Respects XML padding, mirrors tile X coordinates cleanly in RTL, accepts an optional stable
 * [preferWide] hint so soft-keyboard insets never flip tile orientation, and wires explicit
 * directional D-pad focus links on Android TV.
 */
class MultiStreamStageLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    var mode: MultiStreamMode = MultiStreamMode.TWO
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var layoutStyle: MultiStreamLayoutStyle = MultiStreamLayoutStyle.GRID
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var twoStreamArrangement: TwoStreamArrangement = TwoStreamArrangement.AUTO
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var focusedLargeSlotIndex: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** Optional stable window-wide hint (excluding IME) so keyboard appearance never flips tiles. */
    var preferWide: Boolean? = null
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var tileGapPx: Int = (4f * resources.displayMetrics.density).roundToInt()
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** Height of the overlaid activity top bar (0 when hidden), applied to top-row tiles before measure. */
    var topBarInsetPx: Int = 0
        set(value) {
            val coerced = value.coerceAtLeast(0)
            if (field != coerced) {
                field = coerced
                requestLayout()
            }
        }

    /** View ID inside the overlaid top bar that D-pad UP from top-row tiles should focus on Android TV. */
    var topBarFocusTargetId: Int = View.NO_ID
        set(value) {
            if (field != value) {
                field = value
                wireDirectionalFocus(lastBounds)
            }
        }

    private var lastBounds: List<MultiStreamLayoutPolicy.TileBounds> = emptyList()

    val currentBounds: List<MultiStreamLayoutPolicy.TileBounds> get() = lastBounds

    fun isTopRowSlot(slotIndex: Int): Boolean {
        val bound = lastBounds.firstOrNull { it.slotIndex == slotIndex } ?: return slotIndex == 0
        return bound.top <= paddingTop + 2
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)

        val contentW = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val contentH = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        val rawBounds = MultiStreamLayoutPolicy.computeTileBounds(
            stageWidthPx = contentW,
            stageHeightPx = contentH,
            mode = mode,
            layoutStyle = layoutStyle,
            twoStreamArrangement = twoStreamArrangement,
            largeSlotIndex = focusedLargeSlotIndex,
            gapPx = tileGapPx,
            preferWide = preferWide,
        )
        val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val adjustedBounds = rawBounds.map { b ->
            val left = if (isRtl) paddingLeft + (contentW - b.right) else paddingLeft + b.left
            val top = paddingTop + b.top
            b.copy(left = left, top = top)
        }
        lastBounds = adjustedBounds
        val visibleCount = mode.maxSlots

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val tileBound = adjustedBounds.firstOrNull { it.slotIndex == index }
            if (index < visibleCount && tileBound != null) {
                if (child.visibility != View.VISIBLE) child.visibility = View.VISIBLE
                val isTopRow = tileBound.top <= paddingTop + 2
                (child as? MultiStreamTileView)?.applyLayoutGeometry(
                    widthPx = tileBound.width,
                    heightPx = tileBound.height,
                    topBarInsetPx = if (isTopRow) topBarInsetPx else 0,
                )
                child.measure(
                    MeasureSpec.makeMeasureSpec(tileBound.width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(tileBound.height, MeasureSpec.EXACTLY),
                )
            } else {
                if (child.visibility != View.GONE) child.visibility = View.GONE
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val bounds = lastBounds
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val tileBound = bounds.firstOrNull { it.slotIndex == index }
            if (child.visibility == View.VISIBLE && tileBound != null) {
                child.layout(tileBound.left, tileBound.top, tileBound.right, tileBound.bottom)
            }
        }
        wireDirectionalFocus(bounds)
    }

    private fun wireDirectionalFocus(bounds: List<MultiStreamLayoutPolicy.TileBounds>) {
        val visible = bounds.filter { it.slotIndex < childCount && getChildAt(it.slotIndex).visibility == View.VISIBLE }
        for (b in visible) {
            val view = getChildAt(b.slotIndex)
            val cx = b.left + b.width / 2
            val cy = b.top + b.height / 2
            view.nextFocusLeftId = visible
                .filter { it.slotIndex != b.slotIndex && it.right <= b.left + tileGapPx + 2 }
                .minByOrNull { abs((it.top + it.height / 2) - cy) * 2 + (b.left - it.right) }
                ?.let { getChildAt(it.slotIndex).id } ?: View.NO_ID
            view.nextFocusRightId = visible
                .filter { it.slotIndex != b.slotIndex && it.left >= b.right - 2 }
                .minByOrNull { abs((it.top + it.height / 2) - cy) * 2 + (it.left - b.right) }
                ?.let { getChildAt(it.slotIndex).id } ?: View.NO_ID
            view.nextFocusDownId = visible
                .filter { it.slotIndex != b.slotIndex && it.top >= b.bottom - 2 }
                .minByOrNull { abs((it.left + it.width / 2) - cx) * 2 + (it.top - b.bottom) }
                ?.let { getChildAt(it.slotIndex).id } ?: View.NO_ID
            // Top-row tiles route D-pad UP explicitly into the overlaid top toolbar since spatial
            // focus search does not consider an overlapping bar to be strictly above the stage.
            val tileAboveId = visible
                .filter { it.slotIndex != b.slotIndex && it.bottom <= b.top + tileGapPx + 2 }
                .minByOrNull { abs((it.left + it.width / 2) - cx) * 2 + (b.top - it.bottom) }
                ?.let { getChildAt(it.slotIndex).id }
            view.nextFocusUpId = tileAboveId ?: topBarFocusTargetId
        }
    }
}
