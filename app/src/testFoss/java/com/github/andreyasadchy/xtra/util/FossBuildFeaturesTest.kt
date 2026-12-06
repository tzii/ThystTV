package com.github.andreyasadchy.xtra.util

import com.github.andreyasadchy.xtra.ui.chat.translation.chatTranslationBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class FossBuildFeaturesTest {
    @Test fun `the F-Droid build has no Cast, translation or in-app updater`() {
        assertFalse(BuildFeatures.cast)
        assertFalse(BuildFeatures.selfUpdater)
        assertNull(chatTranslationBackend)
        assertNull(BuildFeatures.chatTranslation)
        assertEquals(
            BuildFeatures.TRANSLATION_KEYS + BuildFeatures.CAST_KEYS + BuildFeatures.UPDATER_KEYS,
            BuildFeatures.hiddenPreferenceKeys(debug = true),
        )
    }
}
