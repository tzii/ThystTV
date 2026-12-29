package com.github.andreyasadchy.xtra.ui.settings

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.text.Spanned
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavOptions
import androidx.navigation.Navigation
import androidx.navigation.Navigator
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h1600dp-mdpi")
class WhatsNewSettingsTest {
    private val context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.BaseDarkTheme) }

    private fun highlight(key: String, version: String, added: Boolean = true) =
        SettingHighlight(key, version, R.string.whats_new_chat_delay, added)

    private fun Preference.hasPill() = (title as? Spanned)?.getSpans(0, title!!.length, NewPillSpan::class.java)?.size == 1

    // Registry

    @Test fun `every highlight is a setting that can be opened, listed once`() {
        val settings = settingsSearchItems(context, settingsSearchScreens(context), emptySet()).map { it.key }
        val keys = NewSettingsRegistry.highlights.map { it.key }
        assertEquals(emptyList<String>(), keys.filter { it !in settings })
        assertEquals(keys.distinct(), keys)
    }

    @Test fun `a pill lasts for the version that added the setting and the next minor`() {
        for (installed in listOf("1.8.0", "1.8.2", "1.9.0", "1.9.2-DEBUG")) {
            assertTrue(installed, NewSettingsRegistry.isRecent("1.8.1", installed))
        }
        for (installed in listOf("1.10.0", "1.11.0", "2.0.0")) {
            assertFalse(installed, NewSettingsRegistry.isRecent("1.8.1", installed))
        }
        assertTrue("two digits compare as numbers", NewSettingsRegistry.isRecent("1.9.0", "1.10.0"))
        assertTrue("merged before the version bump", NewSettingsRegistry.isRecent("1.10.0", "1.9.1"))
        assertTrue(NewSettingsRegistry.isRecent("2.0.0", "1.9.1"))
    }

    @Test fun `only recently added settings get a pill`() {
        val highlights = listOf(highlight("fresh", "1.9.0"), highlight("improved", "1.9.0", added = false), highlight("old", "1.6.0"))
        assertEquals(setOf("fresh"), NewSettingsRegistry.newKeys("1.9.1", highlights))
        assertEquals(emptySet<String>(), NewSettingsRegistry.newKeys("1.11.0", highlights))
    }

    @Test fun `highlights are grouped by minor version and age into the last group`() {
        val highlights = listOf(highlight("a", "1.9.1"), highlight("b", "1.9.0"), highlight("c", "1.8.2"), highlight("d", "1.6.0"))
        fun keys(installed: String) = NewSettingsRegistry.groups(installed, highlights).map { (version, group) -> version to group.map { it.key } }
        assertEquals(listOf("1.9" to listOf("a", "b"), "1.8" to listOf("c"), null to listOf("d")), keys("1.9.2"))
        assertEquals(listOf("1.9" to listOf("a", "b"), null to listOf("c", "d")), keys("1.10.0"))
        assertEquals(listOf(null to listOf("a", "b", "c", "d")), keys("2.0.0"))
    }

    // Pill

    @Test fun `the pill marks only the named rows and leaves dialog titles alone`() {
        val screen = PreferenceManager(context).inflateFromResource(context, R.xml.chat_preferences, null)
        screen.markNewSettings(setOf("chat_filter_users"))
        val marked = screen.leafPreferences().filter { it.hasPill() }
        assertEquals(listOf("chat_filter_users"), marked.map { it.key })
        val row = marked.single() as EditTextPreference
        assertEquals("${context.getString(R.string.chat_filter_users)}\u2002${context.getString(R.string.setting_new)}", row.title.toString())
        assertEquals(context.getString(R.string.chat_filter_users), row.dialogTitle.toString())
        assertFalse("the pill must not be cut off", row.isSingleLineTitle)
    }

    @Test fun `the pill wraps as a whole and keeps the line height`() {
        val title = context.getString(R.string.chat_alternating_backgrounds)
        fun layout(text: CharSequence, width: Int) = TextView(context).apply {
            textSize = 16f
            this.text = text
            measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST), 0)
        }
        val plain = layout(title, 1000)
        val marked = layout(titleWithNewPill(context, title), 1000)
        assertEquals("a pill beside the title adds no height", plain.measuredHeight, marked.measuredHeight)
        val wrapped = layout(titleWithNewPill(context, title), plain.measuredWidth + 10)
        assertEquals(2, wrapped.layout.lineCount)
        assertEquals("the pill moves down in one piece", context.getString(R.string.setting_new),
            wrapped.text.substring(wrapped.layout.getLineStart(1)))
        assertEquals("a line with only the pill is a full line", layout("$title\n$title", 1000).measuredHeight, wrapped.measuredHeight)
    }

    // Screen

    @Test fun `the screen lists each highlight under its version with a way to the changelog`() {
        withScreen { fragment, _ ->
            val rows = fragment.preferenceScreen.leafPreferences()
            assertEquals(NewSettingsRegistry.highlights.map { it.key }.toSet() + "changelog",
                rows.map { it.key.removePrefix(WhatsNewSettingsFragment.KEY_PREFIX) }.toSet())
            for (row in rows) {
                assertFalse("${row.key} repeats what its group already says", row.hasPill())
                assertNotNull(row.parent as? PreferenceCategory)
            }
            val delay = rows.single { it.key.endsWith("chat_delay") }
            assertEquals(context.getString(R.string.chat_delay), delay.title)
            assertTrue(delay.summary!!.endsWith("Chat · Messages"))
        }
    }

    @Test fun `a row opens its setting's screen and Back returns to the list`() {
        val destinations = mapOf(
            "player_live_dvr" to R.id.playerSettingsFragment,
            "chat_filter_users" to R.id.chatSettingsFragment,
            "ui_reverse_portrait" to R.id.uiSettingsFragment,
            "spoiler_shield_manage" to R.id.spoilerSettingsFragment,
            "changelog" to R.id.changelogSettingsFragment,
        )
        withScreen { fragment, navController ->
            for ((key, destination) in destinations) {
                fragment.findPreference<Preference>(WhatsNewSettingsFragment.KEY_PREFIX + key)!!.performClick()
                assertEquals(key, destination, navController.currentDestination?.id)
                navController.popBackStack()
                assertEquals(R.id.whatsNewSettingsFragment, navController.currentDestination?.id)
            }
        }
    }

    @Test fun `pills and the screen render in every theme`() {
        val themes = mapOf(
            "dark" to R.style.BaseDarkTheme, "light" to R.style.BaseLightTheme,
            "amoled" to R.style.BaseAmoledTheme, "blue" to R.style.BaseBlueTheme,
            "dark-m2" to R.style.AppCompatDarkTheme, "light-m2" to R.style.AppCompatLightTheme,
            "amoled-m2" to R.style.AppCompatAmoledTheme, "blue-m2" to R.style.AppCompatBlueTheme,
        )
        for ((name, theme) in themes) {
            withScreen(theme) { fragment, _ -> UiTestRender.save(fragment.requireView().rootView.findViewById(CONTAINER), "whats-new-$name") }
            withScreen(theme, ChatPreview()) { fragment, _ ->
                UiTestRender.save(fragment.requireView().rootView.findViewById(CONTAINER), "new-pill-$name")
                val background = MaterialColors.getColor(fragment.requireContext(), android.R.attr.colorBackground, 0)
                assertTrue("$name: the pill is not visible", pillPixels(fragment.requireContext()).any { it != 0 && it != background })
            }
        }
    }

    @Test fun `the pill takes a theme applied after the screen was restored`() {
        val restored = ContextThemeWrapper(context, R.style.BaseDarkTheme)
        val title = titleWithNewPill(restored, "x")
        restored.setTheme(R.style.BaseLightTheme)
        val light = ContextThemeWrapper(context, R.style.BaseLightTheme)
        assertTrue(pillPixels(light).contentEquals(pillPixels(light, title)))
        assertFalse(pillPixels(ContextThemeWrapper(context, R.style.BaseDarkTheme)).contentEquals(pillPixels(light)))
    }

    private fun pillPixels(context: Context, title: CharSequence = titleWithNewPill(context, "x")): IntArray {
        val view = TextView(context).apply { text = title; setTextColor(0) }
        view.measure(0, 0)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    }

    private fun withScreen(
        theme: Int = R.style.BaseDarkTheme,
        fragment: MaterialPreferenceFragment = WhatsNewSettingsFragment(),
        block: (MaterialPreferenceFragment, NavController) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(theme)
        controller.setup()
        val activity = controller.get()
        val container = FrameLayout(activity).apply { id = CONTAINER }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction().add(container.id, fragment).commitNow()
        val navController = NavController(activity).apply {
            navigatorProvider.addNavigator(FakeFragmentNavigator())
            setGraph(R.navigation.settings_nav_graph)
            navigate(R.id.whatsNewSettingsFragment)
        }
        Navigation.setViewNavController(fragment.requireView(), navController)
        container.setBackgroundColor(MaterialColors.getColor(container, android.R.attr.colorBackground))
        container.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, 360, 1600)
        block(fragment, navController)
        controller.pause().stop().destroy()
    }

    /** Follows the real graph without creating the Hilt-backed settings screens. */
    @Navigator.Name("fragment")
    private class FakeFragmentNavigator : Navigator<NavDestination>() {
        override fun createDestination() = NavDestination(this)
        override fun navigate(destination: NavDestination, args: Bundle?, navOptions: NavOptions?, navigatorExtras: Extras?) = destination
        override fun popBackStack() = true
    }

    class ChatPreview : MaterialPreferenceFragment() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) = setPreferencesFromResource(R.xml.chat_preferences, rootKey)
    }

    private companion object {
        val CONTAINER = View.generateViewId()
    }
}
