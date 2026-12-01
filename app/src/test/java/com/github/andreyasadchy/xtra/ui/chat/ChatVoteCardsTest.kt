package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** #129: the poll and prediction cards' voting parts. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class ChatVoteCardsTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.BaseDarkTheme)
    private val binding = FragmentChatBinding.inflate(LayoutInflater.from(context))

    private fun poll(status: String = "ACTIVE", a: Int = 16, b: Int = 9, ids: Boolean = true) = Poll(
        "poll", "Best boss?", status,
        listOf(Poll.PollChoice("Malenia", a, "a".takeIf { ids }), Poll.PollChoice("Radahn", b, "b".takeIf { ids })),
        a + b, 48_000,
    )

    private fun prediction(status: String = "ACTIVE") = Prediction(
        "event", null,
        listOf(Prediction.PredictionOutcome("yes", "Yes", 1000, 10), Prediction.PredictionOutcome("no", "No", 500, 5)),
        120, status, "Will he win?", null,
    )

    private fun rows() = (0 until binding.pollChoices.childCount).map { binding.pollChoices.getChildAt(it) }
    private fun title(index: Int) = rows()[index].findViewById<TextView>(R.id.pollChoiceTitle).text.toString()

    @Test fun `a signed-in viewer gets a button per choice, and a tap votes for it`() {
        val votes = mutableListOf<String>()
        ChatVoteCards.renderPoll(binding, poll(), null, signedIn = true, onVote = { votes += it }, onSignIn = {})
        val buttons = rows().map { it as MaterialButton }
        assertEquals(listOf("Malenia", "Radahn"), buttons.map { it.text.toString() })
        buttons[1].performClick()
        assertEquals(listOf("b"), votes)
        assertFalse(binding.pollSignIn.isVisible)
        assertFalse(binding.pollNotice.isVisible)
    }

    @Test fun `new totals update the buttons in place, so a tap under way is kept`() {
        ChatVoteCards.renderPoll(binding, poll(), null, signedIn = true, onVote = {}, onSignIn = {})
        val first = rows()[0]
        ChatVoteCards.renderPoll(binding, poll(a = 30), null, signedIn = true, onVote = {}, onSignIn = {})
        assertSame(first, rows()[0])
    }

    @Test fun `while the vote is on its way the choices wait`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("poll", "a", sending = true), signedIn = true, onVote = {}, onSignIn = {})
        assertTrue(rows().all { it is MaterialButton && !it.isEnabled })
        assertEquals(context.getString(R.string.poll_voting), binding.pollNotice.text.toString())
    }

    @Test fun `after voting each choice shows its share with a bar, the viewer's checked`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("poll", "a", closed = true), signedIn = true, onVote = {}, onSignIn = {})
        assertEquals("Malenia ✓", title(0))
        assertEquals("Radahn", title(1))
        assertEquals(64, rows()[0].findViewById<LinearProgressIndicator>(R.id.pollChoiceBar).progress)
        assertEquals("36% (9)", rows()[1].findViewById<TextView>(R.id.pollChoiceShare).text.toString())
        assertTrue(rows()[0].contentDescription.contains(context.getString(R.string.poll_choice_mine)))
    }

    @Test fun `screen readers read each result row once, with no extra key focus`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("poll", "a", closed = true), signedIn = true, onVote = {}, onSignIn = {})
        val row = rows()[0]
        assertTrue(ViewCompat.isScreenReaderFocusable(row))
        assertFalse(row.isFocusable)
        val line = row.findViewById<TextView>(R.id.pollChoiceTitle).parent as View
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, line.importantForAccessibility)
    }

    @Test fun `after an unclear answer only that choice can be tried again`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("poll", "a", notice = PollNotice.UNCONFIRMED), signedIn = true, onVote = {}, onSignIn = {})
        val buttons = rows().map { it as MaterialButton }
        assertTrue(buttons[0].isEnabled)
        assertFalse(buttons[1].isEnabled)
        assertEquals(context.getString(R.string.poll_vote_unconfirmed), binding.pollNotice.text.toString())
    }

    @Test fun `a vote from another poll doesn't carry over`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("older", "a", closed = true), signedIn = true, onVote = {}, onSignIn = {})
        assertTrue(rows().all { it is MaterialButton })
    }

    @Test fun `signed out, the card shows the results and Sign in to vote`() {
        var signIn = 0
        ChatVoteCards.renderPoll(binding, poll(), null, signedIn = false, onVote = {}, onSignIn = { signIn++ })
        assertTrue(rows().none { it is MaterialButton })
        assertTrue(binding.pollSignIn.isVisible)
        binding.pollSignIn.performClick()
        assertEquals(1, signIn)
    }

    @Test fun `a sign-in Twitch no longer accepts offers Sign in to vote`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("poll", notice = PollNotice.LOGIN), signedIn = true, onVote = {}, onSignIn = {})
        assertTrue(binding.pollSignIn.isVisible)
        assertEquals(context.getString(R.string.poll_vote_login), binding.pollNotice.text.toString())
    }

    @Test fun `a finished poll marks its winner and offers no vote`() {
        ChatVoteCards.renderPoll(binding, poll(status = "COMPLETED"), null, signedIn = false, onVote = {}, onSignIn = {})
        assertEquals("🏆 Malenia", title(0))
        assertFalse(binding.pollSignIn.isVisible)
    }

    @Test fun `choices without ids can't be voted for`() {
        ChatVoteCards.renderPoll(binding, poll(ids = false), null, signedIn = true, onVote = {}, onSignIn = {})
        assertTrue(rows().none { it is MaterialButton })
    }

    @Test fun `already voted elsewhere shows the results and says so`() {
        ChatVoteCards.renderPoll(binding, poll(), PollVote("poll", closed = true, notice = PollNotice.ALREADY_VOTED), signedIn = true, onVote = {}, onSignIn = {})
        assertEquals(listOf("Malenia", "Radahn"), listOf(title(0), title(1)))
        assertEquals(context.getString(R.string.poll_vote_already), binding.pollNotice.text.toString())
    }

    @Test fun `prediction outcomes open the sheet, and only the viewer's outcome takes more points`() {
        val opened = mutableListOf<String?>()
        ChatVoteCards.renderPrediction(binding, prediction(), null, sending = false, signedIn = true, onOutcome = { opened += it.id }, onSignIn = {})
        val chips = (0 until binding.predictionChoices.childCount).map { binding.predictionChoices.getChildAt(it) as Chip }
        assertEquals(listOf("Yes", "No"), chips.map { it.text.toString() })
        chips[0].performClick()
        assertEquals(listOf<String?>("yes"), opened)
        assertFalse(binding.predictionMine.isVisible)

        ChatVoteCards.renderPrediction(binding, prediction(), PredictionVote("event", "yes", 250), sending = false, signedIn = true, onOutcome = {}, onSignIn = {})
        assertTrue(chips[0].isEnabled)
        assertFalse(chips[1].isEnabled)
        assertEquals(context.getString(R.string.prediction_yours, "250", "Yes"), binding.predictionMine.text.toString())

        ChatVoteCards.renderPrediction(binding, prediction(), null, sending = true, signedIn = true, onOutcome = {}, onSignIn = {})
        assertTrue(chips.none { it.isEnabled })
    }

    @Test fun `a locked prediction keeps the viewer's line but offers no outcome`() {
        ChatVoteCards.renderPrediction(binding, prediction("LOCKED"), PredictionVote("event", "no", 100), sending = false, signedIn = true, onOutcome = {}, onSignIn = {})
        assertFalse(binding.predictionChoices.isVisible)
        assertTrue(binding.predictionMine.isVisible)
        assertFalse(binding.predictionSignIn.isVisible)
    }

    @Test fun `signed out, a prediction offers Sign in to vote`() {
        ChatVoteCards.renderPrediction(binding, prediction(), null, sending = false, signedIn = false, onOutcome = {}, onSignIn = {})
        assertFalse(binding.predictionChoices.isVisible)
        assertTrue(binding.predictionSignIn.isVisible)
    }
}
