package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.util.TypedValue
import androidx.preference.PreferenceGroup
import com.github.andreyasadchy.xtra.R
import com.google.android.material.color.MaterialColors

/** Puts a "New" pill after the title of every setting in this group that [keys] names. */
internal fun PreferenceGroup.markNewSettings(keys: Set<String> = NewSettingsRegistry.newKeys()) {
    leafPreferences().forEach { preference ->
        val title = preference.title
        if (preference.key !in keys || title.isNullOrEmpty()) return@forEach
        // A single-line title would cut the pill off first.
        preference.isSingleLineTitle = false
        preference.title = titleWithNewPill(context, title)
    }
}

/** The pill is part of the text, so it wraps with the title, follows RTL and is read by TalkBack. */
internal fun titleWithNewPill(context: Context, title: CharSequence): CharSequence =
    SpannableStringBuilder(title).append(PILL_GAP).append(
        context.getString(R.string.setting_new),
        NewPillSpan(context),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )

/** An en space: about 8dp beside a title, and a line can break there. */
private const val PILL_GAP = "\u2002"

/**
 * Draws its text as a small tonal pill, centred on the line. The label keeps the title's own
 * color, so it is as readable as the title in every theme and fades with a disabled row.
 */
internal class NewPillSpan(context: Context) : ReplacementSpan() {
    // Read on first draw: a recreated activity restores its settings screen before applying its theme.
    private val background by lazy(LazyThreadSafetyMode.NONE) {
        val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0)
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MaterialColors.compositeARGBWithAlpha(primary, BACKGROUND_ALPHA) }
    }
    private val horizontalPadding = dp(context, 7f)
    private val verticalPadding = dp(context, 1.5f)

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        // Keeps the line as tall as the title's text, also when the pill wraps onto its own line.
        fm?.let(paint::getFontMetricsInt)
        return Math.ceil((labelPaint(paint).measureText(text, start, end) + 2 * horizontalPadding).toDouble()).toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val label = labelPaint(paint)
        val metrics = label.fontMetrics
        val center = y + (paint.ascent() + paint.descent()) / 2
        val halfHeight = (metrics.descent - metrics.ascent) / 2 + verticalPadding
        val width = label.measureText(text, start, end) + 2 * horizontalPadding
        canvas.drawRoundRect(x, center - halfHeight, x + width, center + halfHeight, halfHeight, halfHeight, background)
        canvas.drawText(text, start, end, x + horizontalPadding, center - (metrics.ascent + metrics.descent) / 2, label)
    }

    private fun labelPaint(title: Paint) = TextPaint(title).apply {
        textSize = title.textSize * LABEL_SCALE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun dp(context: Context, value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)

    private companion object {
        /** 28%. */
        const val BACKGROUND_ALPHA = 71
        /** Material's 11sp small label beside a 16sp title. */
        const val LABEL_SCALE = 11f / 16f
    }
}
