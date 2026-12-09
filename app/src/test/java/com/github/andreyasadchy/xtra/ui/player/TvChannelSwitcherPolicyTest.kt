package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvChannelSwitcherPolicyTest {

    @Test fun `isCurrentChannel matches by id first and falls back to case-insensitive login`() {
        val stream = Stream(channelId = "100", channelLogin = "StreamerA")
        assertTrue(TvChannelSwitcherPolicy.isCurrentChannel(stream, "100", "other"))
        assertFalse(TvChannelSwitcherPolicy.isCurrentChannel(stream, "200", "StreamerA"))
        assertTrue(TvChannelSwitcherPolicy.isCurrentChannel(stream, null, "streamera"))
        assertFalse(TvChannelSwitcherPolicy.isCurrentChannel(stream, null, "streamerb"))
    }

    @Test fun `prepareChannels deduplicates and sorts by viewer count descending then name`() {
        val prepared = TvChannelSwitcherPolicy.prepareChannels(
            listOf(
                Stream(channelId = "1", channelLogin = "beta", channelName = "Beta", viewerCount = 500),
                Stream(channelId = "2", channelLogin = "alpha", channelName = "Alpha", viewerCount = 500),
                Stream(channelId = "1", channelLogin = "beta", channelName = "Beta Duplicate", viewerCount = 9999),
                Stream(channelId = "3", channelLogin = "top", channelName = "Top", viewerCount = 2000),
                Stream(channelId = null, channelLogin = null, channelName = "Invalid", viewerCount = 100),
            )
        )
        assertEquals(listOf("3", "2", "1"), prepared.map { it.channelId })
    }

    @Test fun `initialFocusIndex targets current channel or steps cleanly with wrap-around`() {
        val streams = listOf(
            Stream(channelId = "1", channelLogin = "one", viewerCount = 300),
            Stream(channelId = "2", channelLogin = "two", viewerCount = 200),
            Stream(channelId = "3", channelLogin = "three", viewerCount = 100),
        )
        assertEquals(1, TvChannelSwitcherPolicy.initialFocusIndex(streams, "2", null, stepDelta = 0))
        assertEquals(2, TvChannelSwitcherPolicy.initialFocusIndex(streams, "2", null, stepDelta = 1))
        assertEquals(0, TvChannelSwitcherPolicy.initialFocusIndex(streams, "2", null, stepDelta = -1))
        assertEquals(0, TvChannelSwitcherPolicy.initialFocusIndex(streams, "3", null, stepDelta = 1))
        assertEquals(2, TvChannelSwitcherPolicy.initialFocusIndex(streams, "1", null, stepDelta = -1))
        assertEquals(0, TvChannelSwitcherPolicy.initialFocusIndex(streams, "999", null, stepDelta = 1))
        assertEquals(-1, TvChannelSwitcherPolicy.initialFocusIndex(emptyList(), "1", null, stepDelta = 0))
    }
}
