package com.github.andreyasadchy.xtra.ui.following.channels

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChannelBinding
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.ui.channel.bindChannelPin
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class ChannelPagePinTest {
    private val context = RuntimeEnvironment.getApplication()
    private val channel = User(id = "7", login = "caster", name = "Caster", profileImageURL = "https://example.test/i.png")

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context.prefs().edit { clear() }
        context.tokenPrefs().edit { putString(C.USER_ID, "11") }
    }

    @After fun teardown() = Dispatchers.resetMain()

    private fun pins(account: String? = "11") = FollowedChannelPins(context.prefs(), account)

    private fun followingChannels() =
        FollowedChannelsViewModel(context, mock(), mock(), mock(), mock(), mock(), mock(), mock())

    @Test fun `the toolbar item says what a tap does and shows the pinned state`() {
        val themed = ContextThemeWrapper(context, R.style.BaseDarkTheme)
        val item = FragmentChannelBinding.inflate(LayoutInflater.from(themed)).toolbar.menu.findItem(R.id.pinChannel)
        assertFalse("nothing to pin before the channel is known", item.isVisible)
        item.bindChannelPin(themed, null, pins())
        assertFalse(item.isVisible)

        fun check(label: Int, icon: Int) {
            item.bindChannelPin(themed, channel, pins())
            assertTrue(item.isVisible)
            assertEquals(context.getString(label, "Caster"), item.title.toString())
            assertEquals(icon, shadowOf(item.icon).createdFromResId)
        }
        check(R.string.following_pin_channel, R.drawable.ic_following_pin_outline)
        pins().setPinned(channel, true)
        check(R.string.following_unpin_channel, R.drawable.ic_following_pin)
        pins().setPinned(channel, false)
        check(R.string.following_pin_channel, R.drawable.ic_following_pin_outline)
    }

    @Test fun `a pin from the channel page reaches an open Following list and back`() {
        val following = followingChannels()
        assertTrue(following.pins.value.isEmpty())
        pins().setPinned(channel, true)
        shadowOf(context.mainLooper).idle()
        val pinned = following.pins.value.single()
        assertEquals(listOf("7", "caster", "Caster", channel.profileImageURL), listOf(pinned.id, pinned.login, pinned.name, pinned.profileImageURL))

        following.setPinned(channel, false)
        assertFalse(pins().isPinned("7"))
    }

    @Test fun `two screens don't drop each other's pins, and one change reloads the list once`() {
        val following = followingChannels()
        pins().setPinned(channel, true)
        following.setPinned(User(id = "8", login = "other"), true)
        assertEquals(listOf("7", "8"), pins().read().map { it.id })
        val shown = following.pins.value
        assertEquals(listOf("7", "8"), shown.map { it.id })
        shadowOf(context.mainLooper).idle()
        assertSame(shown, following.pins.value)
    }

    @Test fun `pins stay with their account`() {
        pins("11").setPinned(channel, true)
        assertTrue(pins("11").isPinned("7"))
        assertFalse(pins("22").isPinned("7"))
        assertFalse(pins(null).isPinned("7"))
    }

    @Test fun `a repeated pin or a channel without an ID changes nothing`() {
        pins().setPinned(channel, true)
        pins().setPinned(channel, true)
        pins().setPinned(User(login = "nobody"), true)
        assertEquals(listOf("7"), pins().read().map { it.id })
        assertFalse(pins().isPinned(null))
    }
}
