package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.os.Parcelable
import android.util.SparseArray
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.SheetPredictionBinding
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * #129: the prediction sheet keeps the amount picked across a configuration change. The
 * sheet doesn't save it; the dialog's view state does, so the chips and the field need ids.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class PredictionSheetLayoutTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)

    private fun restored(pick: (SheetPredictionBinding) -> Unit): SheetPredictionBinding {
        val before = SheetPredictionBinding.inflate(LayoutInflater.from(context))
        pick(before)
        val state = SparseArray<Parcelable>()
        before.root.saveHierarchyState(state)
        return SheetPredictionBinding.inflate(LayoutInflater.from(context)).also { it.root.restoreHierarchyState(state) }
    }

    @Test fun `a preset amount stays picked`() {
        val after = restored { it.predictionSheetAmounts.check(R.id.predictionAmount1000) }
        assertEquals(R.id.predictionAmount1000, after.predictionSheetAmounts.checkedChipId)
    }

    @Test fun `a custom amount stays picked with its number`() {
        val after = restored {
            it.predictionSheetAmounts.check(R.id.predictionAmountCustom)
            it.predictionSheetCustom.setText("250")
        }
        assertEquals(R.id.predictionAmountCustom, after.predictionSheetAmounts.checkedChipId)
        assertEquals("250", after.predictionSheetCustom.text.toString())
    }
}
