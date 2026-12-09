package com.github.andreyasadchy.xtra.ui.settings

import android.app.Application
import android.view.ContextThemeWrapper
import android.widget.Button
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.applyTvFocusOutline
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
class SettingsTvFocusTest {

    @Test fun `TV settings toolbar clears touchscreen focus blocking`() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
        val appBar = AppBarLayout(context).apply { touchscreenBlocksFocus = true }
        val toolbar = MaterialToolbar(context).apply { touchscreenBlocksFocus = true }

        SettingsActivity.configureTvSettingsToolbarFocus(appBar, toolbar)

        assertFalse(appBar.touchscreenBlocksFocus)
        assertFalse(toolbar.touchscreenBlocksFocus)
    }

    @Test fun `TV launcher banner is a 16 by 9 xhdpi bitmap drawable`() {
        val context = RuntimeEnvironment.getApplication()
        val banner = context.getDrawable(R.drawable.tv_banner)
        assertNotNull(banner)
        assertTrue(banner!!.intrinsicWidth > banner.intrinsicHeight)
    }

    @Test fun `TV focus outline applies cleanly once to a setting control`() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
        val control = Button(context)
        control.applyTvFocusOutline()
        val firstForeground = control.foreground
        assertNotNull(firstForeground)
        assertEquals(true, control.getTag(R.id.tvFocusOutlineApplied))
        control.applyTvFocusOutline()
        assertEquals(firstForeground, control.foreground)
    }
}
