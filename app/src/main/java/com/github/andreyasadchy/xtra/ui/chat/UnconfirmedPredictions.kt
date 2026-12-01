package com.github.andreyasadchy.xtra.ui.chat

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Predictions sent without a clear answer (#129), one per account and event. While one is
 * here, only that exact spend, under its transaction id, may be sent again.
 *
 * Kept for the whole process, so a new chat screen still finds it: another channel and back,
 * or the restart after signing in. `ChatVotingViewModel` also keeps a copy in its saved
 * state for after process death.
 */
@Singleton
class UnconfirmedPredictions @Inject constructor() {
    private val spends = mutableListOf<PendingPrediction>()

    @Synchronized
    fun find(accountId: String, eventId: String) = spends.find { it.accountId == accountId && it.eventId == eventId }

    /** Replaces any earlier spend of the same account on the same event. */
    @Synchronized
    fun put(spend: PendingPrediction) {
        spends.removeAll { it.accountId == spend.accountId && it.eventId == spend.eventId }
        spends += spend
    }

    @Synchronized
    fun remove(spend: PendingPrediction) {
        spends.remove(spend)
    }

    @Synchronized
    fun all() = spends.toList()
}
