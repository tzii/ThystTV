package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * A prediction is saved as unconfirmed just before it is sent. Found on the 1.7.2 candidate: while
 * the first try was on its way, the button read "Try again (2,222)" under "Predicting…". A real
 * retry keeps "Try again" while it is sent.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class PredictionSheetRetryLabelTest {
    @Test fun `a first spend on its way keeps the Predict label`() {
        assertFalse(PredictionSheet.offersRetry(unconfirmed = true, sending = true, retrying = false))
    }

    @Test fun `a retry on its way keeps Try again`() {
        assertTrue(PredictionSheet.offersRetry(unconfirmed = true, sending = true, retrying = true))
    }

    @Test fun `a spend left unclear offers Try again`() {
        assertTrue(PredictionSheet.offersRetry(unconfirmed = true, sending = false, retrying = false))
        assertTrue(PredictionSheet.offersRetry(unconfirmed = true, sending = false, retrying = true))
    }

    @Test fun `no unconfirmed spend offers Predict`() {
        assertFalse(PredictionSheet.offersRetry(unconfirmed = false, sending = false, retrying = false))
        assertFalse(PredictionSheet.offersRetry(unconfirmed = false, sending = true, retrying = false))
    }
}
