package com.github.andreyasadchy.xtra.util

import org.junit.Assert.assertEquals
import org.junit.Test

class BuildFeaturesTest {
    @Test fun `a build with every feature hides no settings`() {
        assertEquals(emptySet<String>(), BuildFeatures.hiddenPreferenceKeys(translation = true, cast = true, selfUpdater = true, debug = true))
    }

    @Test fun `each missing feature hides only its own rows`() {
        assertEquals(BuildFeatures.TRANSLATION_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = false, cast = true, selfUpdater = true, debug = true))
        assertEquals(BuildFeatures.CAST_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = true, cast = false, selfUpdater = true, debug = true))
        assertEquals(BuildFeatures.UPDATER_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = true, cast = true, selfUpdater = false, debug = true))
    }

    @Test fun `release builds hide debug-only experiments`() {
        assertEquals(BuildFeatures.DEBUG_BUILD_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = true, cast = true, selfUpdater = true, debug = false))
    }
}
