package com.github.andreyasadchy.xtra.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TwitchHandoffTest {
    @Test fun publicLinksContainOnlyTheValidatedIdentifierAndPlaybackTime() {
        assertEquals("https://www.twitch.tv/a_99", TwitchHandoff.live("a_99"))
        assertNull(TwitchHandoff.live("name?token=bad"))
        assertNull(TwitchHandoff.live("../videos"))
        assertNull(TwitchHandoff.live(null))
        assertEquals("https://www.twitch.tv/videos/12?t=0s", TwitchHandoff.recording("12", 0, false))
        assertEquals("https://www.twitch.tv/videos/12?t=125s", TwitchHandoff.recording("12", 125900, false))
        assertEquals("https://www.twitch.tv/videos/12", TwitchHandoff.recording("12", -1, false))
        assertNull(TwitchHandoff.recording("12", 125900, true))
        assertNull(TwitchHandoff.recording("12#fragment", 125900, false))
        assertNull(TwitchHandoff.recording("0", null, false))
    }
}
