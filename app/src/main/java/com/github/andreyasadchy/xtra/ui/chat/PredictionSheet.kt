package com.github.andreyasadchy.xtra.ui.chat

import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.SheetPredictionBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.NumberFormat
import javax.inject.Inject

/**
 * The sheet a prediction outcome opens (#129): the viewer's balance, an amount (10, 100,
 * 1,000 or their own) and a "Predict <amount>" button, the only thing that spends points.
 * It closes once Twitch confirms the prediction, or when the prediction locks or ends.
 */
@AndroidEntryPoint
class PredictionSheet : BottomSheetDialogFragment() {
    @Inject lateinit var sessions: ChannelPointRewardsSessionProvider
    private val voting: ChatVotingViewModel by viewModels({ requireParentFragment() })
    private val chat: ChatViewModel by viewModels({ requireParentFragment() })
    private var binding: SheetPredictionBinding? = null
    private var preselected = false

    private val eventId get() = requireArguments().getString(EVENT_ID)!!
    private val outcomeId get() = requireArguments().getString(OUTCOME_ID)!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val content = SheetPredictionBinding.inflate(inflater, container, false)
        binding = content
        preselected = savedInstanceState?.getBoolean(PRESELECTED) == true
        return content.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val content = binding ?: return
        BottomSheetBehavior.from(view.parent as View).apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        val number = NumberFormat.getIntegerInstance()
        PRESETS.forEach { (id, points) -> content.root.findViewById<Chip>(id).text = number.format(points) }
        content.predictionSheetAmounts.setOnCheckedStateChangeListener { _, _ -> render() }
        content.predictionSheetCustom.addTextChangedListener { render() }
        content.predictionSheetConfirm.setOnClickListener {
            amount()?.let { voting.predict(session(), eventId, outcomeId, it) }
        }
        content.predictionSheetSignIn.setOnClickListener {
            (parentFragment as? ChatFragment)?.signInToVote()
            dismiss()
        }
        // Before collecting, so an earlier sheet's state is never read as this one's.
        voting.openPrediction(session(), eventId, outcomeId)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(voting.sheet, chat.prediction.card) { sheet, card -> sheet to card }.collect { (state, card) ->
                    val sheet = state.takeIf { it.eventId == eventId && it.outcomeId == outcomeId } ?: PredictionSheetState()
                    val prediction = card?.item?.takeIf { it.id == eventId }
                    // Locked, ended or replaced: nothing left to predict on, unless a spend is on its way.
                    if (sheet.placed || ((prediction == null || prediction.status != "ACTIVE") && !sheet.sending)) {
                        dismissAllowingStateLoss()
                        return@collect
                    }
                    if (prediction != null) {
                        content.predictionSheetTitle.text = getString(
                            R.string.prediction_sheet_title, prediction.outcomes?.find { it.id == outcomeId }?.title.orEmpty(),
                        )
                        content.predictionSheetEvent.text = prediction.title
                    }
                    render()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(PRESELECTED, preselected)
    }

    private fun session() = sessions.current(requireArguments().getString(CHANNEL_ID), requireArguments().getString(CHANNEL_LOGIN))

    /** The amount picked, or the unconfirmed one that alone may be sent again. */
    private fun amount(): Int? {
        val content = binding ?: return null
        voting.pendingFor(session(), eventId)?.let { return if (it.outcomeId == outcomeId) it.points else null }
        val checked = content.predictionSheetAmounts.checkedChipId
        return PRESETS.find { it.first == checked }?.second
            ?: if (checked == R.id.predictionAmountCustom) content.predictionSheetCustom.text?.toString()?.toIntOrNull() else null
    }

    private fun render() {
        val content = binding ?: return
        val state = voting.sheet.value.takeIf { it.eventId == eventId && it.outcomeId == outcomeId } ?: PredictionSheetState()
        val number = NumberFormat.getIntegerInstance()
        val pending = voting.pendingFor(session(), eventId)
        val balance = state.balance
        content.predictionSheetBalance.isVisible = balance != null
        balance?.let { content.predictionSheetBalance.text = getString(R.string.channel_rewards_balance, number.format(it)) }
        if (!preselected && balance != null && pending == null && content.predictionSheetAmounts.checkedChipId == View.NO_ID) {
            preselected = true
            PRESETS.lastOrNull { it.second <= balance && it.second <= DEFAULT_POINTS }?.let { content.predictionSheetAmounts.check(it.first) }
        }
        // An unconfirmed spend fixes the amount: only it can be sent again.
        val locked = pending != null || state.busy
        PRESETS.forEach { (id, points) ->
            content.root.findViewById<View>(id).isEnabled = !locked && (balance == null || points <= balance)
        }
        content.predictionAmountCustom.isEnabled = !locked
        val custom = content.predictionSheetAmounts.checkedChipId == R.id.predictionAmountCustom && pending == null
        content.predictionSheetCustomLayout.isVisible = custom
        content.predictionSheetCustom.isEnabled = !locked
        content.predictionSheetProgress.isVisible = state.busy
        val amount = amount()
        val notice = when (state.notice) {
            PredictionNotice.LOGIN -> getString(R.string.prediction_login)
            PredictionNotice.SIGN_IN_AGAIN -> getString(R.string.prediction_login_again)
            PredictionNotice.LOAD_FAILED -> getString(R.string.prediction_load_failed)
            PredictionNotice.MINIMUM -> getString(R.string.prediction_minimum, number.format(ChatVotingViewModel.MIN_POINTS))
            PredictionNotice.INSUFFICIENT -> getString(R.string.prediction_insufficient)
            PredictionNotice.MAX_POINTS -> state.pointsLeft?.let { getString(R.string.prediction_max_points_left, number.format(it)) }
                ?: getString(R.string.prediction_max_points)
            PredictionNotice.OTHER_OUTCOME -> getString(R.string.prediction_other_outcome)
            PredictionNotice.ENDED -> getString(R.string.prediction_ended)
            PredictionNotice.TERMS -> getString(R.string.prediction_terms)
            PredictionNotice.REGION -> getString(R.string.prediction_region)
            PredictionNotice.NOT_ALLOWED -> getString(R.string.prediction_not_allowed)
            PredictionNotice.RATE_LIMITED -> getString(R.string.chat_vote_rate_limited)
            PredictionNotice.FAILED -> getString(R.string.prediction_failed)
            PredictionNotice.UNCONFIRMED -> getString(R.string.prediction_unconfirmed)
            PredictionNotice.UNCONFIRMED_OTHER -> getString(R.string.prediction_unconfirmed_other)
            null -> when {
                state.sending -> getString(R.string.prediction_sending)
                state.busy -> getString(R.string.prediction_loading)
                custom && amount != null && amount < ChatVotingViewModel.MIN_POINTS ->
                    getString(R.string.prediction_minimum, number.format(ChatVotingViewModel.MIN_POINTS))
                balance != null && amount != null && amount > balance -> getString(R.string.prediction_insufficient)
                else -> null
            }
        }
        content.predictionSheetNotice.isVisible = notice != null
        content.predictionSheetNotice.text = notice
        content.predictionSheetSignIn.isVisible = state.notice == PredictionNotice.LOGIN || state.notice == PredictionNotice.SIGN_IN_AGAIN
        content.predictionSheetConfirm.text = when {
            amount == null -> getString(R.string.prediction_confirm_empty)
            offersRetry(pending != null, state.sending, state.retrying) -> getString(R.string.prediction_retry, number.format(amount))
            else -> getString(R.string.prediction_confirm, number.format(amount))
        }
        content.predictionSheetConfirm.isEnabled = !state.busy && amount != null && amount >= ChatVotingViewModel.MIN_POINTS &&
            (pending != null || balance == null || amount <= balance)
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (activity?.isChangingConfigurations != true) voting.closeSheet()
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "predictionSheet"
        private const val CHANNEL_ID = "predictionChannelId"
        private const val CHANNEL_LOGIN = "predictionChannelLogin"
        private const val EVENT_ID = "predictionEventId"
        private const val OUTCOME_ID = "predictionOutcomeId"
        private const val PRESELECTED = "predictionPreselected"
        private const val DEFAULT_POINTS = 100
        private val PRESETS = listOf(R.id.predictionAmount10 to 10, R.id.predictionAmount100 to 100, R.id.predictionAmount1000 to 1000)

        /**
         * "Try again" is for a spend an earlier try left unclear, also while it is sent again. A
         * first spend is saved as unconfirmed just before it is sent, so while it is on its way
         * the button keeps "Predict <points>".
         */
        internal fun offersRetry(unconfirmed: Boolean, sending: Boolean, retrying: Boolean) =
            unconfirmed && (!sending || retrying)

        fun newInstance(channelId: String, channelLogin: String, eventId: String, outcomeId: String) = PredictionSheet().apply {
            arguments = Bundle().apply {
                putString(CHANNEL_ID, channelId)
                putString(CHANNEL_LOGIN, channelLogin)
                putString(EVENT_ID, eventId)
                putString(OUTCOME_ID, outcomeId)
            }
        }
    }
}
