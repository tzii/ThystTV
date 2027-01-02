package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.core.content.edit
import androidx.fragment.app.FragmentManager
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentPlayerBinding
import com.github.andreyasadchy.xtra.model.MutedSegment
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.VodChapter
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.OfflineRepository
import com.github.andreyasadchy.xtra.ui.UiTestRender
import com.github.andreyasadchy.xtra.ui.chat.ChatFragment
import com.github.andreyasadchy.xtra.ui.chat.VodChatSearchSheet
import com.github.andreyasadchy.xtra.ui.chat.ChatViewModel
import com.github.andreyasadchy.xtra.ui.chat.VodChatInsights
import com.github.andreyasadchy.xtra.ui.common.ProtectedCategory
import com.github.andreyasadchy.xtra.ui.common.ProtectedChannel
import com.github.andreyasadchy.xtra.ui.common.SpoilerShield
import com.github.andreyasadchy.xtra.ui.common.SpoilerShieldRules
import com.github.andreyasadchy.xtra.ui.player.PlayerFragment
import com.github.andreyasadchy.xtra.ui.player.PlayerViewModel
import com.github.andreyasadchy.xtra.ui.view.VodTimeBar
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** The real seek bar and the player's own spoiler rules, with a stand-in for playback. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [28], qualifiers = "mdpi")
class VodChatPlayerTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
    private val repository = mock<GraphQLRepository>()
    private val downloads = mock<OfflineRepository>()
    private val model = PlayerViewModel(repository, mock(), mock(), mock(), mock(), mock(), null, null, mock(), mock(), mock(), mock(), downloads)
    private val bar = FragmentPlayerBinding.inflate(LayoutInflater.from(context)).playerControls.progressBar
    private val fragment: PlayerFragment = mock(defaultAnswer = Mockito.CALLS_REAL_METHODS)

    // A quiet 1000 second recording with one burst at 600.
    private val update = VodChatInsights.Update(
        VodChatActivity().apply {
            for (second in 0 until 1000 step 5) add(second * 1000L, "quiet$second", "a", "A", "hm")
            repeat(60) { add(600_000, "burst$it", "a", "A", "unbelievable ending") }
            markLoaded(0, 1000)
        },
        1,
    )

    @Before fun setup() {
        context.prefs().edit { clear() }
        doReturn(context).whenever(fragment).context
        doReturn(Bundle().apply {
            putString("channelId", "c1")
            putString("gameId", "g1")
            putString("gameName", "Chess")
        }).whenever(fragment).arguments
        doReturn(1_000_000L).whenever(fragment).getDuration()
        doReturn(250_000L).whenever(fragment).getCurrentPosition()
        ReflectionHelpers.setField(fragment, "viewModel\$delegate", lazyOf(model))
        openAs(PlayerFragment.OFFLINE_VIDEO)
    }

    private fun openAs(videoType: String) {
        ReflectionHelpers.setField(fragment, "videoType", videoType)
        ReflectionHelpers.setField(fragment, "vodHeatmap", VodHeatmapController(bar) { fragment.vodChatSpoilerLimit() != null })
        fragment.onVodChatLoaded(update)
        bar.setDuration(1_000_000)
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(1016, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(26, View.MeasureSpec.EXACTLY),
        )
        bar.layout(0, 0, 1016, 26)
    }

    private fun draw(): Bitmap = Bitmap.createBitmap(1016, 26, Bitmap.Config.ARGB_8888).also { bar.draw(Canvas(it)) }

    /** Opacity near the top of the bar, where only the busiest part reaches. */
    private fun Bitmap.peakAt(second: Int) = Color.alpha(getPixel(8 + second, 3))

    private fun assertHidden() {
        val image = draw()
        bar.setChatActivity(null)
        assertTrue("The bar must look as it does without chat", image.sameAs(draw()))
        assertNull(fragment.vodChatPeaks())
        assertFalse(fragment.hasVodChatHighlights())
        assertEquals(250_000L, fragment.vodChatSpoilerLimit())
    }

    private fun assertShown() {
        assertTrue(draw().peakAt(600) > 0)
        assertEquals("unbelievable ending", fragment.vodChatPeaks()!!.single().sample)
        assertTrue(fragment.hasVodChatHighlights())
        assertNull(fragment.vodChatSpoilerLimit())
    }

    private fun protect(rules: SpoilerShieldRules) {
        SpoilerShield.saveRules(context.prefs(), rules)
        bar.onDurationChanged!!.invoke()
    }

    @Test fun `the curve peaks at the burst, clear of the track and muted parts`() {
        assertShown()
        bar.setMutedSegments(listOf(MutedSegment(550_000, 700_000)))
        bar.setPosition(300_000)
        val image = draw()
        assertEquals(0, image.peakAt(200))
        assertEquals(VodTimeBar.MUTED_COLOR, image.getPixel(8 + 600, 13))
        assertEquals("The scrubber stays on top", Color.WHITE, image.getPixel(8 + 300, 13))
        // The played side of quiet chat is brighter.
        assertTrue(Color.alpha(image.getPixel(8 + 100, 9)) > Color.alpha(image.getPixel(8 + 900, 9)))
        bar.setBackgroundColor(Color.BLACK)
        UiTestRender.save(bar, "vod-heatmap")
    }

    @Test fun `a length known only later draws the curve then`() {
        bar.setDuration(0)
        assertNull(fragment.vodChatPeaks()?.firstOrNull())
        bar.setDuration(1_000_000)
        assertShown()
    }

    @Test fun `a protected channel hides the curve, highlights and later chat, and brings them back`() {
        // Protection doesn't depend on whether titles are also hidden.
        context.prefs().edit { putBoolean(C.SPOILER_SHIELD_HIDE_TITLES, false) }
        protect(SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1"))))
        assertHidden()
        fragment.seekToVodChatHighlight(592_000)
        verify(fragment, never()).seek(592_000)
        protect(SpoilerShieldRules())
        assertShown()
        fragment.seekToVodChatHighlight(592_000)
        verify(fragment).seek(592_000)
    }

    @Test fun `a protected category hides them for the recording or any chapter in it`() {
        protect(SpoilerShieldRules(categories = listOf(ProtectedCategory(id = "g1", name = "Chess"))))
        assertHidden()
        protect(SpoilerShieldRules(categories = listOf(ProtectedCategory(id = "g2", name = "Racing"))))
        assertHidden() // A download has no chapters, so Racing could come later in it.
        model.spoilerChapters.value = listOf(VodChapter("g1", "Chess", 0))
        bar.onDurationChanged!!.invoke()
        assertShown()
        model.spoilerChapters.value = listOf(VodChapter("g1", "Chess", 0), VodChapter("g2", "Racing", 60_000))
        bar.onDurationChanged!!.invoke()
        assertHidden()
        model.spoilerChapters.value = null
        openAs(PlayerFragment.VIDEO)
        assertHidden() // Until the chapters are known.
        model.gamesList.value = listOf(Game(id = "g1", name = "Chess"))
        bar.onDurationChanged!!.invoke()
        assertShown()
        model.gamesList.value = listOf(Game(id = "g1", name = "Chess"), Game(id = "g2", name = "Racing"))
        bar.onDurationChanged!!.invoke()
        assertHidden()
    }

    @Test fun `a downloaded clip has only its own category`() {
        fragment.arguments!!.putBoolean("offlineClip", true)
        protect(SpoilerShieldRules(categories = listOf(ProtectedCategory(id = "g2", name = "Racing"))))
        assertNull(fragment.vodChatSpoilerLimit())
        protect(SpoilerShieldRules(categories = listOf(ProtectedCategory(id = "g1", name = "Chess"))))
        assertEquals(250_000L, fragment.vodChatSpoilerLimit())
    }

    @Test fun `a protection change reaches open search and highlights, and a seek reaches search`() {
        val dialog = mock<VodHighlightsDialog>()
        val fragments = mock<FragmentManager>()
        doReturn(listOf(dialog)).whenever(fragments).fragments
        doReturn(fragments).whenever(fragment).childFragmentManager
        val sheet = mock<VodChatSearchSheet>()
        val chat = mock<ChatFragment>(defaultAnswer = Mockito.CALLS_REAL_METHODS)
        ReflectionHelpers.setField(chat, "viewModel\$delegate", lazyOf(mock<ChatViewModel>()))
        ReflectionHelpers.setField(chat, "vodSearchPanel", sheet)
        ReflectionHelpers.setField(fragment, "chatFragment", chat)

        chat.updatePosition(5_000)
        verify(sheet).onLimitChanged()
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "refreshVodChatProtection")
        verify(sheet, times(2)).onLimitChanged()
        verify(dialog, never()).dismissAllowingStateLoss()
        SpoilerShield.saveRules(context.prefs(), SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1"))))
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "refreshVodChatProtection")
        verify(sheet, times(3)).onLimitChanged()
        verify(dialog).dismissAllowingStateLoss()
        // A filter change clears the chat behind the list.
        fragment.onVodChatLoaded(null)
        verify(dialog, times(2)).dismissAllowingStateLoss()
    }

    private fun chapterRequests(): List<String> {
        ReflectionHelpers.callInstanceMethod<Unit>(fragment, "refreshVodChatProtection")
        shadowOf(Looper.getMainLooper()).idle()
        return mockingDetails(repository).invocations.map { it.method.name.substringBefore('$') } +
            mockingDetails(downloads).invocations.map { it.method.name }
    }

    @Test fun `chapters are only looked up when a protected category needs them`() {
        doReturn(mock<FragmentManager>()).whenever(fragment).childFragmentManager
        fragment.arguments!!.apply {
            putString("chatUrl", "chat.json")
            putString("videoId", "123")
            putInt("offlineVideoId", 7)
        }
        assertTrue(chapterRequests().isEmpty())
        protect(SpoilerShieldRules(channels = listOf(ProtectedChannel(id = "c1"))))
        assertTrue("A channel rule doesn't depend on chapters", chapterRequests().isEmpty())
        protect(SpoilerShieldRules(categories = listOf(ProtectedCategory(id = "g2", name = "Racing"))))
        assertEquals(listOf("getVideoById"), chapterRequests())
        openAs(PlayerFragment.VIDEO)
        assertEquals("The player loads the list it shows itself", 1, chapterRequests().size)
        context.prefs().edit { putBoolean(C.PLAYER_GAMESBUTTON, false) }
        assertEquals(1, chapterRequests().count { it.startsWith("loadVideoChapters") })
        context.prefs().edit { putBoolean(C.CHAT_DISABLE, true) }
        model.spoilerChapters.value = null
        assertEquals(1, chapterRequests().count { it.startsWith("loadVideoChapters") })
    }

    @Test fun `spoiler-free videos hide them too`() {
        context.prefs().edit { putBoolean(C.PLAYER_SPOILER_FREE_VODS, true) }
        bar.onDurationChanged!!.invoke()
        assertHidden()
    }

    @Test fun `a chat seek stays inside the recording`() {
        fragment.seekToVodChat(-5)
        verify(fragment).seek(0)
        fragment.seekToVodChat(2_000_000)
        verify(fragment).seek(1_000_000)
    }

    @Test fun `a released controller leaves the bar alone`() {
        val controller = VodHeatmapController(bar) { false }
        controller.onChatLoaded(update)
        assertNotNull(controller.peaks())
        controller.release()
        assertNull(bar.onDurationChanged)
        assertNull(controller.peaks())
    }
}
