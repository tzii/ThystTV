package com.github.andreyasadchy.xtra.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildFeaturesTest {
    @Test fun `a build with every feature hides no settings`() {
        assertEquals(emptySet<String>(), BuildFeatures.hiddenPreferenceKeys(translation = true, cast = true, selfUpdater = true))
    }

    @Test fun `each missing feature hides only its own rows`() {
        assertEquals(BuildFeatures.TRANSLATION_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = false, cast = true, selfUpdater = true))
        assertEquals(BuildFeatures.CAST_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = true, cast = false, selfUpdater = true))
        assertEquals(BuildFeatures.UPDATER_KEYS, BuildFeatures.hiddenPreferenceKeys(translation = true, cast = true, selfUpdater = false))
    }

    @Test fun `this build ships Cast and the in-app updater`() {
        assertTrue(BuildFeatures.cast)
        assertTrue(BuildFeatures.selfUpdater)
    }
}
