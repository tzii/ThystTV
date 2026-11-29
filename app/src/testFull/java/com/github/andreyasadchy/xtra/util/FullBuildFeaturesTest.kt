package com.github.andreyasadchy.xtra.util

import com.github.andreyasadchy.xtra.ui.chat.translation.MlKitChatTranslation
import com.github.andreyasadchy.xtra.ui.chat.translation.chatTranslationBackend
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The GitHub build must keep the real implementations, not foss's no-ops. */
class FullBuildFeaturesTest {
    @Test fun `the full build ships Cast, translation and the in-app updater`() {
        assertTrue(BuildFeatures.cast)
        assertTrue(BuildFeatures.selfUpdater)
        assertSame(MlKitChatTranslation, chatTranslationBackend)
    }
}
