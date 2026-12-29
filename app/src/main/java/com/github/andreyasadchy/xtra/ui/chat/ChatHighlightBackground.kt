package com.github.andreyasadchy.xtra.ui.chat

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

/**
 * Marks a message the viewer asked to highlight: a light tint that keeps the text readable, and
 * a solid bar at the start edge, inside the row's padding, that stands out without the tint.
 */
internal class ChatHighlightBackground(@param:ColorInt val accent: Int, density: Float) : LayerDrawable(
    arrayOf(ColorDrawable(tint(accent)), ColorDrawable(accent))
) {
    init {
        setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
        setLayerWidth(1, (BAR_WIDTH_DP * density).roundToInt())
    }

    companion object {
        /** 18%. */
        private const val TINT_ALPHA = 46
        private const val BAR_WIDTH_DP = 3f

        @ColorInt fun tint(@ColorInt accent: Int) = ColorUtils.setAlphaComponent(accent, TINT_ALPHA)
    }
}
