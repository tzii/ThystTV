package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.text.NumberFormat
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The voting parts of the chat's poll and prediction cards (#129).
 *
 * Poll and prediction updates arrive every second or so while people vote, so the views are
 * rebuilt only when the choices change; otherwise they are updated in place, and a tap that
 * is under way is never lost to a rebuild.
 */
internal object ChatVoteCards {

    /**
     * Choice buttons while the viewer can vote; once they voted (or can't), each choice with
     * a bar and its share, the viewer's choice checked and, once the poll ends, the winner marked.
     */
    fun renderPoll(
        binding: FragmentChatBinding,
        poll: Poll,
        vote: PollVote?,
        signedIn: Boolean,
        onVote: (choiceId: String) -> Unit,
        onSignIn: () -> Unit,
    ) {
        val context = binding.root.context
        val mine = vote?.takeIf { it.pollId == poll.id }
        val active = poll.status == "ACTIVE"
        val choices = poll.choices.orEmpty()
        val votable = active && signedIn && poll.id != null && choices.isNotEmpty() && choices.all { it.id != null } &&
            mine?.closed != true
        val container = binding.pollChoices
        val layout = listOf(if (votable) "vote" else "results") + choices.map { it.id ?: it.title.orEmpty() }
        if (container.tag != layout) {
            container.removeAllViews()
            choices.forEach { container.addView(if (votable) choiceButton(context) else resultRow(context)) }
            container.tag = layout
        }
        if (votable) {
            choices.forEachIndexed { index, choice ->
                (container.getChildAt(index) as MaterialButton).apply {
                    text = choice.title
                    // After an unclear answer only that choice may be tried again.
                    val retryOnly = mine?.notice == PollNotice.UNCONFIRMED && mine.choiceId != null && mine.choiceId != choice.id
                    isEnabled = mine?.sending != true && !retryOnly
                    setOnClickListener { choice.id?.let(onVote) }
                }
            }
        } else {
            val total = max(poll.totalVotes ?: 0, 1)
            // Only a finished poll marks its winners.
            val winningTotal = if (!active) choices.maxOfOrNull { it.totalVotes ?: 0 } else null
            val number = NumberFormat.getInstance()
            choices.forEachIndexed { index, choice ->
                val votes = choice.totalVotes ?: 0
                val percent = ((votes.toLong() * 100.0) / total).roundToInt().coerceIn(0, 100)
                bindResultRow(
                    container.getChildAt(index), choice.title.orEmpty(), percent,
                    context.getString(R.string.poll_choice_result, percent, number.format(votes)),
                    winner = winningTotal != null && winningTotal == votes,
                    mine = mine?.closed == true && mine.choiceId != null && mine.choiceId == choice.id,
                )
            }
        }
        val notice = when {
            mine?.sending == true -> R.string.poll_voting
            else -> when (mine?.notice) {
                PollNotice.ALREADY_VOTED -> R.string.poll_vote_already
                PollNotice.ENDED -> R.string.poll_vote_ended
                PollNotice.NOT_ALLOWED -> R.string.poll_vote_not_allowed
                PollNotice.RATE_LIMITED -> R.string.chat_vote_rate_limited
                PollNotice.FAILED -> R.string.poll_vote_failed
                PollNotice.UNCONFIRMED -> R.string.poll_vote_unconfirmed
                PollNotice.LOGIN -> R.string.poll_vote_login
                null -> null
            }
        }
        binding.pollNotice.isVisible = notice != null
        notice?.let { binding.pollNotice.setText(it) }
        // Also when Twitch no longer accepts the viewer's token.
        binding.pollSignIn.isVisible = active && (!signedIn || mine?.notice == PollNotice.LOGIN)
        binding.pollSignIn.setOnClickListener { onSignIn() }
    }

    /**
     * Outcome buttons while the viewer can predict, and the viewer's prediction once Twitch
     * confirmed it. A viewer can add points to their outcome but not pick another one.
     */
    fun renderPrediction(
        binding: FragmentChatBinding,
        prediction: Prediction,
        mine: PredictionVote?,
        sending: Boolean,
        signedIn: Boolean,
        onOutcome: (Prediction.PredictionOutcome) -> Unit,
        onSignIn: () -> Unit,
    ) {
        val context = binding.root.context
        val active = prediction.status == "ACTIVE"
        val outcomes = prediction.outcomes.orEmpty()
        val myPrediction = mine?.takeIf { it.eventId == prediction.id }
        val votable = active && signedIn && prediction.id != null && outcomes.isNotEmpty() && outcomes.all { it.id != null }
        val group = binding.predictionChoices
        group.isVisible = votable
        if (votable) {
            val layout = outcomes.map { it.id }
            if (group.tag != layout) {
                group.removeAllViews()
                outcomes.forEach { _ -> group.addView(Chip(context).apply { isCheckable = false }) }
                group.tag = layout
            }
            outcomes.forEachIndexed { index, outcome ->
                (group.getChildAt(index) as Chip).apply {
                    text = outcome.title
                    isEnabled = !sending && (myPrediction == null || myPrediction.outcomeId == outcome.id)
                    setOnClickListener { onOutcome(outcome) }
                }
            }
        }
        val myOutcome = myPrediction?.let { vote -> outcomes.find { it.id == vote.outcomeId } }
        binding.predictionMine.isVisible = myOutcome != null
        if (myPrediction != null && myOutcome != null) {
            binding.predictionMine.text = context.getString(
                R.string.prediction_yours, NumberFormat.getInstance().format(myPrediction.points), myOutcome.title,
            )
        }
        binding.predictionSignIn.isVisible = active && !signedIn
        binding.predictionSignIn.setOnClickListener { onSignIn() }
    }

    private fun choiceButton(context: Context) =
        MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

    private fun resultRow(context: Context): View {
        val density = context.resources.displayMetrics.density
        val title = TextView(context).apply {
            id = R.id.pollChoiceTitle
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            TextViewCompat.setTextAppearance(this, textAppearance(context, com.google.android.material.R.attr.textAppearanceBodyLarge))
        }
        val share = TextView(context).apply {
            id = R.id.pollChoiceShare
            TextViewCompat.setTextAppearance(this, textAppearance(context, com.google.android.material.R.attr.textAppearanceBodyMedium))
            setPaddingRelative((8 * density).roundToInt(), 0, 0, 0)
        }
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // The row's description reads the title and the share once.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(share, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val bar = LinearProgressIndicator(context).apply {
            id = R.id.pollChoiceBar
            max = 100
            trackThickness = (4 * density).roundToInt()
            trackCornerRadius = (2 * density).roundToInt()
            // The row's description already says the share.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * density).roundToInt(), 0, (4 * density).roundToInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // One stop per choice for screen readers, without adding a key focus stop on TV.
            ViewCompat.setScreenReaderFocusable(this, true)
            addView(line)
            addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (2 * density).roundToInt()
            })
        }
    }

    private fun bindResultRow(row: View, title: String, percent: Int, share: String, winner: Boolean, mine: Boolean) {
        val context = row.context
        row.findViewById<TextView>(R.id.pollChoiceTitle).text = buildString {
            if (winner) append("🏆 ")
            append(title)
            if (mine) append(" ✓")
        }
        row.findViewById<TextView>(R.id.pollChoiceShare).text = share
        row.findViewById<LinearProgressIndicator>(R.id.pollChoiceBar).setProgressCompat(percent, false)
        row.contentDescription = listOfNotNull(
            title, share,
            context.getString(R.string.poll_choice_winner_description).takeIf { winner },
            context.getString(R.string.poll_choice_mine).takeIf { mine },
        ).joinToString(", ")
    }

    private fun textAppearance(context: Context, attr: Int): Int {
        val values = context.obtainStyledAttributes(intArrayOf(attr))
        return try {
            values.getResourceId(0, 0)
        } finally {
            values.recycle()
        }
    }
}
