package com.github.andreyasadchy.xtra.ui.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelPointsWatcherTest {

    @Test
    fun policy_handlesChatHiddenDisabledBackgroundAndMissingWebToken() {
        assertTrue(ChannelPointsPolicy.shouldCollect(collectPointsPref = true, hasGqlToken = true))
        assertFalse(ChannelPointsPolicy.shouldCollect(collectPointsPref = false, hasGqlToken = true))
        assertFalse(ChannelPointsPolicy.shouldCollect(collectPointsPref = true, hasGqlToken = false))

        // Active foreground chat with PubSub + web token handles minute-watched
        assertTrue(
            ChannelPointsPolicy.chatHandlesMinuteWatched(
                inBackground = false, keepChatOpenInBackground = false,
                chatDisabled = false, pubSubEnabled = true, chatActive = true, hasWebTokenOrIntegrity = true,
            )
        )
        // Chat disabled / disconnected / PubSub off / no web token (TV login) / background without keepChatOpen -> watcher must handle it
        assertFalse(ChannelPointsPolicy.chatHandlesMinuteWatched(false, false, true, true, true, true))
        assertFalse(ChannelPointsPolicy.chatHandlesMinuteWatched(false, false, false, false, true, true))
        assertFalse(ChannelPointsPolicy.chatHandlesMinuteWatched(false, false, false, true, false, true))
        assertFalse(ChannelPointsPolicy.chatHandlesMinuteWatched(false, false, false, true, true, false))
        assertFalse(ChannelPointsPolicy.chatHandlesMinuteWatched(true, false, false, true, true, true))
        assertTrue(ChannelPointsPolicy.chatHandlesMinuteWatched(true, true, false, true, true, true))

        assertTrue(ChannelPointsPolicy.shouldSendMinuteWatched(true, true, "u1", "s1", chatHandlesMinuteWatched = false))
        assertFalse(ChannelPointsPolicy.shouldSendMinuteWatched(true, true, "u1", "s1", chatHandlesMinuteWatched = true))
        assertFalse(ChannelPointsPolicy.shouldSendMinuteWatched(true, true, null, "s1", chatHandlesMinuteWatched = false))
        assertFalse(ChannelPointsPolicy.shouldSendMinuteWatched(true, true, "u1", null, chatHandlesMinuteWatched = false))
    }

    @Test
    fun watcher_claimsBonusChestAndSendsMinutesWhenChatHiddenOrInactive() = runTest {
        var minutesSent = 0
        val claimedIds = mutableListOf<String>()
        var notifications = 0
        var availableClaim: String? = "claim-1"

        val watcher = ChannelPointsWatcher(
            scope = this,
            intervalMs = 60_000L,
            isEnabled = { true },
            isWatching = { it == "streamer" },
            shouldSendMinuteWatched = { true },
            getUserId = { "user-1" },
            getStreamId = { "stream-1" },
            sendMinuteWatched = { _, _, _, _ -> minutesSent++ },
            fetchAvailableClaimId = { availableClaim },
            claimBonus = { _, id -> claimedIds.add(id); true },
            onBonusClaimed = { notifications++ },
            claimTracker = ChannelPointsClaimTracker(),
        )

        watcher.start("ch-1", "streamer")
        advanceTimeBy(60_000L)
        runCurrent()

        assertEquals(1, minutesSent)
        assertEquals(listOf("claim-1"), claimedIds)
        assertEquals(1, notifications)

        // Same claim ID still cached on next minute -> not claimed twice, minute-watched still sent
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, minutesSent)
        assertEquals(listOf("claim-1"), claimedIds)
        assertEquals(1, notifications)

        // New chest appears -> claimed and notified
        availableClaim = "claim-2"
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, minutesSent)
        assertEquals(listOf("claim-1", "claim-2"), claimedIds)
        assertEquals(2, notifications)

        watcher.stop()
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(3, minutesSent)
    }

    @Test
    fun watcher_stillClaimsBonusChestWithoutDuplicatingMinutesWhenChatHandlesMinutes() = runTest {
        var minutesSent = 0
        val claimedIds = mutableListOf<String>()
        var notifications = 0

        val watcher = ChannelPointsWatcher(
            scope = this,
            intervalMs = 60_000L,
            isEnabled = { true },
            isWatching = { true },
            shouldSendMinuteWatched = { false },
            getUserId = { "user-1" },
            getStreamId = { "stream-1" },
            sendMinuteWatched = { _, _, _, _ -> minutesSent++ },
            fetchAvailableClaimId = { "bonus-99" },
            claimBonus = { _, id -> claimedIds.add(id); true },
            onBonusClaimed = { notifications++ },
            claimTracker = ChannelPointsClaimTracker(),
        )

        watcher.start("ch-1", "streamer")
        advanceTimeBy(60_000L)
        runCurrent()

        assertEquals(0, minutesSent)
        assertEquals(listOf("bonus-99"), claimedIds)
        assertEquals(1, notifications)
        watcher.stop()
    }

    @Test
    fun watcher_skipsTickWhenPausedOrDisabledAndDoesNotNotifyOnFailedClaim() = runTest {
        var watching = false
        var notifications = 0
        var claimResult = false

        val watcher = ChannelPointsWatcher(
            scope = this,
            intervalMs = 60_000L,
            isEnabled = { true },
            isWatching = { watching },
            shouldSendMinuteWatched = { true },
            getUserId = { "user-1" },
            getStreamId = { "stream-1" },
            sendMinuteWatched = { _, _, _, _ -> error("must not run while paused") },
            fetchAvailableClaimId = { "claim-fail" },
            claimBonus = { _, _ -> claimResult },
            onBonusClaimed = { notifications++ },
            claimTracker = ChannelPointsClaimTracker(),
        )

        watcher.start("ch-1", "streamer")
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(0, notifications)

        // Resumed watching, but claim mutation returns false -> no notification
        watching = true
        watcher.runTick("ch-1", "streamer")
        assertEquals(0, notifications)

        // Claim succeeds on retry because failed claim wasn't cached as lastClaimedId
        claimResult = true
        watcher.runTick("ch-1", "streamer")
        assertEquals(1, notifications)
        watcher.stop()
    }

    @Test
    fun sharedClaimTracker_deduplicatesConcurrentAndSequentialBonusClaimsBetweenPlayerAndChat() = runTest {
        val tracker = ChannelPointsClaimTracker(maxCompleted = 4)
        val mutationSubmitted = CompletableDeferred<Unit>()
        val allowMutationFinish = CompletableDeferred<Unit>()
        var totalMutations = 0
        var watcherNotifications = 0

        val watcher = ChannelPointsWatcher(
            scope = this,
            intervalMs = 60_000L,
            isEnabled = { true },
            isWatching = { true },
            shouldSendMinuteWatched = { false },
            getUserId = { "user-1" },
            getStreamId = { "stream-1" },
            sendMinuteWatched = { _, _, _, _ -> },
            fetchAvailableClaimId = { "bonus-race-1" },
            claimBonus = { _, _ ->
                totalMutations++
                true
            },
            onBonusClaimed = { watcherNotifications++ },
            claimTracker = tracker,
        )

        // Simulate chat starting a bonus claim that is still in-flight when watcher ticks concurrently.
        val chatJob = launch {
            tracker.claimOnce("bonus-race-1") {
                totalMutations++
                mutationSubmitted.complete(Unit)
                allowMutationFinish.await()
                true
            }
        }
        mutationSubmitted.await()

        // Watcher ticks while chat claim is in-flight -> must NOT submit a second mutation.
        watcher.runTick("ch-1", "streamer")
        assertEquals(1, totalMutations)
        assertEquals(0, watcherNotifications)

        // Chat claim finishes -> subsequent watcher tick must STILL skip the completed claim ID.
        allowMutationFinish.complete(Unit)
        chatJob.join()
        watcher.runTick("ch-1", "streamer")
        assertEquals(1, totalMutations)
        assertEquals(0, watcherNotifications)

        // A failed claim releases the ID so a retry can claim it once.
        assertFalse(tracker.claimOnce("bonus-retry") { false })
        assertTrue(tracker.claimOnce("bonus-retry") { true })
        assertFalse(tracker.claimOnce("bonus-retry") { error("must not re-claim completed ID") })
    }
}
