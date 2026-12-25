package com.github.andreyasadchy.xtra.ui.stats

import com.github.andreyasadchy.xtra.ui.adaptive.WidthTier

object StatsDashboardSpanPolicy {

    private const val COMPACT_LANDSCAPE_MAX_HEIGHT_DP = 500

    fun spanCountFor(widthTier: WidthTier, isLandscape: Boolean, screenHeightDp: Int): Int {
        if (isLandscape && screenHeightDp <= COMPACT_LANDSCAPE_MAX_HEIGHT_DP) {
            return when (widthTier) {
                WidthTier.COMPACT -> 2
                WidthTier.MEDIUM -> 2
                WidthTier.EXPANDED -> 12
            }
        }

        return when (widthTier) {
            WidthTier.COMPACT -> 1
            WidthTier.MEDIUM -> 2
            WidthTier.EXPANDED -> 12
        }
    }

    fun spanSizeFor(widthTier: WidthTier, cardType: StatsCardType, spanCount: Int): Int = spanCount
}
