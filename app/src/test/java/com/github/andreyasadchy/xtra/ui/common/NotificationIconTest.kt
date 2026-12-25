package com.github.andreyasadchy.xtra.ui.common

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.DisplayMetrics
import android.util.TypedValue
import com.github.andreyasadchy.xtra.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class NotificationIconTest {
    private val context get() = RuntimeEnvironment.getApplication()

    // Density-specific PNGs of the old Xtra icon used to win over the vector.
    @Test @Config(sdk = [23, 28]) fun `every density selects the gem vector`() {
        val densities = listOf(
            DisplayMetrics.DENSITY_MEDIUM,
            DisplayMetrics.DENSITY_HIGH,
            DisplayMetrics.DENSITY_XHIGH,
            DisplayMetrics.DENSITY_XXHIGH,
            DisplayMetrics.DENSITY_XXXHIGH,
        )
        for (density in densities) {
            val value = TypedValue()
            context.resources.getValueForDensity(R.drawable.notification_icon, density, value, true)
            assertTrue("$density dpi selects ${value.string}", value.string.endsWith("/notification_icon.xml"))
        }
    }

    // API 23 ignores fillType (added in 24), so the cutout has to come from the path winding.
    @Test @Config(sdk = [23, 28]) fun `play cutout does not depend on fillType`() {
        var paths = 0
        context.resources.getXml(R.drawable.notification_icon).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == "path") {
                    paths++
                    assertNull(parser.getAttributeValue("http://schemas.android.com/apk/res/android", "fillType"))
                }
            }
        }
        assertEquals(1, paths)
    }

    // Robolectric's native graphics start at API 26. Without a fillType, API 28 uses the same
    // non-zero winding rule as API 23.
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun `play cutout is transparent at every density`() {
        for (size in listOf(24, 36, 48, 72, 96)) { // 24dp from mdpi to xxxhdpi.
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            context.getDrawable(R.drawable.notification_icon)!!.apply {
                setBounds(0, 0, size, size)
                draw(Canvas(bitmap))
            }
            assertEquals("play cutout at $size px", 0, Color.alpha(bitmap.getPixel(size * 15 / 32, size / 2)))
            assertEquals("gem body at $size px", Color.WHITE, bitmap.getPixel(size * 15 / 64, size / 2))
            assertEquals("outside the gem at $size px", 0, Color.alpha(bitmap.getPixel(0, 0)))
            bitmap.recycle()
        }
    }
}
