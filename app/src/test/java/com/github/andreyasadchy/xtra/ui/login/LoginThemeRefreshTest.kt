package com.github.andreyasadchy.xtra.ui.login

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.ActivityLoginBinding
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LoginThemeRefreshTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun `a switch to the dark theme recolors the sign-in screen and keeps its WebViews`() {
        val context = ContextThemeWrapper(app, R.style.BaseLightTheme)
        val live = ActivityLoginBinding.inflate(LayoutInflater.from(context))
        val webView = live.webView
        val lightText = live.havingTrouble.currentTextColor

        // As applyTheme does for the activity: the new style is applied over the current theme.
        context.setTheme(R.style.BaseDarkTheme)
        LoginThemeRefresh.apply(context, R.layout.activity_login, live.root)

        val dark = ActivityLoginBinding.inflate(LayoutInflater.from(ContextThemeWrapper(app, R.style.BaseDarkTheme)))
        assertNotEquals(lightText, dark.havingTrouble.currentTextColor)
        assertEquals(dark.havingTrouble.currentTextColor, live.havingTrouble.currentTextColor)
        assertEquals(dark.deviceCodePane.codeText.currentTextColor, live.deviceCodePane.codeText.currentTextColor)
        assertEquals(dark.deviceCodePane.next.currentTextColor, live.deviceCodePane.next.currentTextColor)
        assertEquals(dark.deviceCodeLogin.currentTextColor, live.deviceCodeLogin.currentTextColor)
        assertEquals(dark.textZoom.imageTintList?.defaultColor, live.textZoom.imageTintList?.defaultColor)
        assertSame(webView, live.webView)
    }

    @Test fun `through the activity's view factory the twin's buttons are the same Material buttons`() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.BaseLightTheme)
        val activity = controller.create().get()
        // As on screen: AppCompat's factory makes <Button> a MaterialButton.
        val live = ActivityLoginBinding.inflate(activity.layoutInflater)
        assertTrue(live.deviceCodeLogin is MaterialButton)
        val lightTint = live.deviceCodeLogin.backgroundTintList?.defaultColor

        activity.setTheme(R.style.BaseDarkTheme)
        LoginThemeRefresh.apply(activity, R.layout.activity_login, live.root)

        val dark = ActivityLoginBinding.inflate(activity.layoutInflater)
        val button = live.deviceCodeLogin as MaterialButton
        val darkButton = dark.deviceCodeLogin as MaterialButton
        assertNotEquals(lightTint, darkButton.backgroundTintList?.defaultColor)
        assertEquals(darkButton.backgroundTintList?.defaultColor, button.backgroundTintList?.defaultColor)
        assertEquals(darkButton.rippleColor?.defaultColor, button.rippleColor?.defaultColor)
        assertEquals((dark.deviceCodePane.next as MaterialButton).backgroundTintList?.defaultColor,
            (live.deviceCodePane.next as MaterialButton).backgroundTintList?.defaultColor)
        assertEquals(dark.deviceCodePane.codeText.highlightColor, live.deviceCodePane.codeText.highlightColor)
        controller.destroy()
    }

    @Test fun `copying keeps a view's padding and skips a view of another class`() {
        val twin = FrameLayout(app).apply {
            addView(TextView(app).apply {
                id = 1
                setTextColor(Color.RED)
                background = InsetDrawable(ColorDrawable(Color.BLUE), 20)
            })
            addView(View(app).apply {
                id = 2
                background = ColorDrawable(Color.GREEN)
            })
        }
        val live = FrameLayout(app).apply {
            addView(TextView(app).apply {
                id = 1
                setPadding(7, 8, 9, 10)
            })
            addView(TextView(app).apply { id = 2 })
        }

        LoginThemeRefresh.copy(twin, live)

        val text = live.findViewById<TextView>(1)
        assertEquals(Color.RED, text.currentTextColor)
        assertTrue(text.background is InsetDrawable)
        assertEquals(listOf(7, 8, 9, 10), listOf(text.paddingLeft, text.paddingTop, text.paddingRight, text.paddingBottom))
        // A WebView in the live layout faces a plain view in the twin: left alone.
        assertNull(live.findViewById<View>(2).background)
    }
}
