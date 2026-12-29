package com.github.andreyasadchy.xtra.ui.player

/**
 * Pure lifecycle guards preventing stale paused player fragments from reopening after
 * swipe-from-Recents or background OS process death, while preserving background audio,
 * PiP, Cast, configuration changes, Don't-keep-activities with a live service, and
 * active playback notification taps.
 */
internal object PlayerLifecyclePolicy {
    /**
     * When Android recreates [MainActivity] with a savedInstanceState, FragmentManager
     * resurrects any previously open PlayerFragment. Drop it on mobile if no playback service
     * or Cast session is alive in this process, the ViewModel wasn't already holding an open
     * player (configuration change), and this wasn't an active notification launch.
     */
    fun shouldDropRestoredPlayerFragment(
        isTv: Boolean,
        hasLiveService: Boolean,
        isCastActive: Boolean,
        isViewModelPlayerOpen: Boolean,
        isNotificationLaunch: Boolean,
    ): Boolean {
        if (isTv) return false
        if (hasLiveService || isCastActive || isViewModelPlayerOpen || isNotificationLaunch) return false
        return true
    }

    /**
     * When returning to an existing [MainActivity] after the task was swiped from Recents
     * (`onTaskRemoved` stopped the service and cleared media), drop the orphaned PlayerFragment
     * before its `onStart()` can restart playback.
     */
    fun shouldDropTaskRemovedPlayerFragment(
        isTv: Boolean,
        hasFragment: Boolean,
        taskRemoved: Boolean,
        hasLiveService: Boolean,
        isCastActive: Boolean,
    ): Boolean = !isTv && hasFragment && taskRemoved && !hasLiveService && !isCastActive
}
