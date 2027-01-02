package com.github.andreyasadchy.xtra.ui.multistream

import kotlin.math.roundToInt

/**
 * Pure geometry policy for 2-stream and 4-stream Multi-Stream layouts across all Android form
 * factors: portrait phone, landscape phone, unfolded foldables (e.g. HONOR Magic V5), tablets,
 * and Android TV.
 */
object MultiStreamLayoutPolicy {

    const val WIDE_BREAKPOINT_DP = 600
    private const val TWO_FOCUS_PRIMARY_PORTRAIT_RATIO = 0.65f
    private const val TWO_FOCUS_PRIMARY_LANDSCAPE_RATIO = 0.68f
    private const val FOUR_FOCUS_PRIMARY_PORTRAIT_RATIO = 0.64f
    private const val FOUR_FOCUS_PRIMARY_LANDSCAPE_RATIO = 0.72f
    private const val PORTRAIT_CHAT_HEIGHT_RATIO = 0.36f
    private const val SIDE_CHAT_MAX_WIDTH_RATIO = 0.32f
    private const val SIDE_CHAT_PREFERRED_DP = 300f
    private const val SIDE_CHAT_MIN_DP = 240f
    private const val PORTRAIT_CHAT_MIN_DP = 180f

    data class TileBounds(
        val slotIndex: Int,
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val isPrimaryLarge: Boolean,
    ) {
        val right: Int get() = left + width
        val bottom: Int get() = top + height
    }

    enum class ChatDockMode {
        NONE,
        BOTTOM_DRAWER,
        SIDE_PANE,
    }

    data class ChatPlacement(
        val dockMode: ChatDockMode,
        val stageWidthPx: Int,
        val stageHeightPx: Int,
        val chatWidthPx: Int,
        val chatHeightPx: Int,
    )

    /**
     * Whether the current window is wide enough to prefer side-by-side layout and a side chat pane
     * (landscape phone, unfolded foldable, tablet, or Android TV).
     */
    fun isWideFormFactor(widthDp: Int, heightDp: Int, isTv: Boolean): Boolean {
        if (isTv) return true
        return widthDp >= WIDE_BREAKPOINT_DP || widthDp > heightDp
    }

    /**
     * Computes how the content area splits between the multi-stream video stage and the optional
     * active chat pane.
     *
     * Pass [windowWidthDp] and [windowHeightDp] (the unshrunk window size before IME insets) so
     * opening the soft keyboard on a portrait phone never flips the chat into a narrow side pane.
     */
    fun computeChatPlacement(
        containerWidthPx: Int,
        containerHeightPx: Int,
        density: Float,
        isTv: Boolean,
        isChatVisible: Boolean,
        hasActiveStream: Boolean,
        windowWidthDp: Int? = null,
        windowHeightDp: Int? = null,
    ): ChatPlacement {
        if (containerWidthPx <= 0 || containerHeightPx <= 0) {
            return ChatPlacement(ChatDockMode.NONE, 0, 0, 0, 0)
        }
        if (!isChatVisible || !hasActiveStream) {
            return ChatPlacement(
                dockMode = ChatDockMode.NONE,
                stageWidthPx = containerWidthPx,
                stageHeightPx = containerHeightPx,
                chatWidthPx = 0,
                chatHeightPx = 0,
            )
        }
        val safeDensity = density.coerceAtLeast(0.5f)
        val widthDp = windowWidthDp?.takeIf { it > 0 } ?: (containerWidthPx / safeDensity).roundToInt()
        val heightDp = windowHeightDp?.takeIf { it > 0 } ?: (containerHeightPx / safeDensity).roundToInt()
        val useSidePane = isWideFormFactor(widthDp, heightDp, isTv)
        return if (useSidePane) {
            val preferredPx = (SIDE_CHAT_PREFERRED_DP * safeDensity).roundToInt()
            val minPx = (SIDE_CHAT_MIN_DP * safeDensity).roundToInt()
            val maxPx = (containerWidthPx * SIDE_CHAT_MAX_WIDTH_RATIO).roundToInt()
            val chatWidth = preferredPx.coerceAtMost(maxPx).coerceAtLeast(minPx.coerceAtMost(maxPx))
                .coerceIn(0, (containerWidthPx / 2).coerceAtLeast(0))
            ChatPlacement(
                dockMode = ChatDockMode.SIDE_PANE,
                stageWidthPx = (containerWidthPx - chatWidth).coerceAtLeast(0),
                stageHeightPx = containerHeightPx,
                chatWidthPx = chatWidth,
                chatHeightPx = containerHeightPx,
            )
        } else {
            val minPx = (PORTRAIT_CHAT_MIN_DP * safeDensity).roundToInt()
            val targetPx = (containerHeightPx * PORTRAIT_CHAT_HEIGHT_RATIO).roundToInt()
            val maxPx = (containerHeightPx * 0.45f).roundToInt()
            val chatHeight = targetPx.coerceAtLeast(minPx.coerceAtMost(maxPx))
                .coerceIn(0, maxPx.coerceAtLeast(0))
            ChatPlacement(
                dockMode = ChatDockMode.BOTTOM_DRAWER,
                stageWidthPx = containerWidthPx,
                stageHeightPx = (containerHeightPx - chatHeight).coerceAtLeast(0),
                chatWidthPx = containerWidthPx,
                chatHeightPx = chatHeight,
            )
        }
    }

    /**
     * Computes exact pixel bounds for each visible slot inside [stageWidthPx] x [stageHeightPx].
     *
     * Pass [preferWide] when the stable window orientation (excluding IME insets) should decide
     * wide vs portrait layout so opening the keyboard does not flip tiles unexpectedly.
     */
    fun computeTileBounds(
        stageWidthPx: Int,
        stageHeightPx: Int,
        mode: MultiStreamMode,
        layoutStyle: MultiStreamLayoutStyle,
        twoStreamArrangement: TwoStreamArrangement,
        largeSlotIndex: Int,
        gapPx: Int,
        preferWide: Boolean? = null,
    ): List<TileBounds> {
        if (stageWidthPx <= 0 || stageHeightPx <= 0) return emptyList()
        val gap = gapPx.coerceAtLeast(0)
        val count = mode.maxSlots
        val clampedLarge = largeSlotIndex.coerceIn(0, count - 1)
        val isWide = preferWide ?: (stageWidthPx > stageHeightPx)

        return when (mode) {
            MultiStreamMode.TWO -> computeTwoStreamBounds(
                stageWidthPx = stageWidthPx,
                stageHeightPx = stageHeightPx,
                layoutStyle = layoutStyle,
                arrangement = twoStreamArrangement,
                largeSlotIndex = clampedLarge,
                isWide = isWide,
                gap = gap,
            )
            MultiStreamMode.FOUR -> computeFourStreamBounds(
                stageWidthPx = stageWidthPx,
                stageHeightPx = stageHeightPx,
                layoutStyle = layoutStyle,
                largeSlotIndex = clampedLarge,
                isWide = isWide,
                gap = gap,
            )
        }
    }

    private fun computeTwoStreamBounds(
        stageWidthPx: Int,
        stageHeightPx: Int,
        layoutStyle: MultiStreamLayoutStyle,
        arrangement: TwoStreamArrangement,
        largeSlotIndex: Int,
        isWide: Boolean,
        gap: Int,
    ): List<TileBounds> {
        val sideBySide = when (arrangement) {
            TwoStreamArrangement.SIDE_BY_SIDE -> true
            TwoStreamArrangement.STACKED -> false
            TwoStreamArrangement.AUTO -> isWide
        }
        return if (layoutStyle == MultiStreamLayoutStyle.GRID) {
            if (sideBySide) {
                val usableW = (stageWidthPx - gap).coerceAtLeast(0)
                val firstW = usableW / 2
                val secondW = usableW - firstW
                listOf(
                    TileBounds(0, 0, 0, firstW, stageHeightPx, isPrimaryLarge = false),
                    TileBounds(1, firstW + gap, 0, secondW, stageHeightPx, isPrimaryLarge = false),
                )
            } else {
                val usableH = (stageHeightPx - gap).coerceAtLeast(0)
                val firstH = usableH / 2
                val secondH = usableH - firstH
                listOf(
                    TileBounds(0, 0, 0, stageWidthPx, firstH, isPrimaryLarge = false),
                    TileBounds(1, 0, firstH + gap, stageWidthPx, secondH, isPrimaryLarge = false),
                )
            }
        } else {
            val secondarySlot = if (largeSlotIndex == 0) 1 else 0
            if (sideBySide) {
                val usableW = (stageWidthPx - gap).coerceAtLeast(0)
                val primaryW = (usableW * TWO_FOCUS_PRIMARY_LANDSCAPE_RATIO).roundToInt().coerceIn(0, usableW)
                val secondaryW = usableW - primaryW
                listOf(
                    TileBounds(largeSlotIndex, 0, 0, primaryW, stageHeightPx, isPrimaryLarge = true),
                    TileBounds(secondarySlot, primaryW + gap, 0, secondaryW, stageHeightPx, isPrimaryLarge = false),
                ).sortedBy { it.slotIndex }
            } else {
                val usableH = (stageHeightPx - gap).coerceAtLeast(0)
                val primaryH = (usableH * TWO_FOCUS_PRIMARY_PORTRAIT_RATIO).roundToInt().coerceIn(0, usableH)
                val secondaryH = usableH - primaryH
                listOf(
                    TileBounds(largeSlotIndex, 0, 0, stageWidthPx, primaryH, isPrimaryLarge = true),
                    TileBounds(secondarySlot, 0, primaryH + gap, stageWidthPx, secondaryH, isPrimaryLarge = false),
                ).sortedBy { it.slotIndex }
            }
        }
    }

    private fun computeFourStreamBounds(
        stageWidthPx: Int,
        stageHeightPx: Int,
        layoutStyle: MultiStreamLayoutStyle,
        largeSlotIndex: Int,
        isWide: Boolean,
        gap: Int,
    ): List<TileBounds> {
        if (layoutStyle == MultiStreamLayoutStyle.GRID) {
            val usableW = (stageWidthPx - gap).coerceAtLeast(0)
            val usableH = (stageHeightPx - gap).coerceAtLeast(0)
            val col0W = usableW / 2
            val col1W = usableW - col0W
            val row0H = usableH / 2
            val row1H = usableH - row0H
            return listOf(
                TileBounds(0, 0, 0, col0W, row0H, isPrimaryLarge = false),
                TileBounds(1, col0W + gap, 0, col1W, row0H, isPrimaryLarge = false),
                TileBounds(2, 0, row0H + gap, col0W, row1H, isPrimaryLarge = false),
                TileBounds(3, col0W + gap, row0H + gap, col1W, row1H, isPrimaryLarge = false),
            )
        }

        // 1-large + 3-small focus layout
        val others = (0 until 4).filter { it != largeSlotIndex }
        val result = ArrayList<TileBounds>(4)
        if (isWide) {
            val usableW = (stageWidthPx - gap).coerceAtLeast(0)
            val primaryW = (usableW * FOUR_FOCUS_PRIMARY_LANDSCAPE_RATIO).roundToInt().coerceIn(0, usableW)
            val sideW = usableW - primaryW
            val sideLeft = primaryW + gap
            val usableSideH = (stageHeightPx - gap * 2).coerceAtLeast(0)
            val eachH = usableSideH / 3
            val lastH = usableSideH - eachH * 2
            result.add(TileBounds(largeSlotIndex, 0, 0, primaryW, stageHeightPx, isPrimaryLarge = true))
            others.forEachIndexed { idx, slotIndex ->
                val top = idx * (eachH + gap)
                val height = if (idx == 2) lastH else eachH
                result.add(TileBounds(slotIndex, sideLeft, top, sideW, height, isPrimaryLarge = false))
            }
        } else {
            val usableH = (stageHeightPx - gap).coerceAtLeast(0)
            val primaryH = (usableH * FOUR_FOCUS_PRIMARY_PORTRAIT_RATIO).roundToInt().coerceIn(0, usableH)
            val stripH = usableH - primaryH
            val stripTop = primaryH + gap
            val usableStripW = (stageWidthPx - gap * 2).coerceAtLeast(0)
            val eachW = usableStripW / 3
            val lastW = usableStripW - eachW * 2
            result.add(TileBounds(largeSlotIndex, 0, 0, stageWidthPx, primaryH, isPrimaryLarge = true))
            others.forEachIndexed { idx, slotIndex ->
                val left = idx * (eachW + gap)
                val width = if (idx == 2) lastW else eachW
                result.add(TileBounds(slotIndex, left, stripTop, width, stripH, isPrimaryLarge = false))
            }
        }
        return result.sortedBy { it.slotIndex }
    }
}
