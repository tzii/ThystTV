package com.github.andreyasadchy.xtra.util.chat

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** #129: a vote names Twitch's choice id, so the poll update must carry it. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [28])
class PubSubPollTest {
    // The shape of a polls.<channelId> POLL_UPDATE message (twitch4j PollData, snake_case).
    private val update = JSONObject(
        """
        {"type":"POLL_UPDATE","data":{"poll":{
          "poll_id":"poll-1","title":"Best boss?","status":"ACTIVE","remaining_duration_milliseconds":48000,
          "settings":{"multi_choice":{"is_enabled":false},"channel_points_votes":{"is_enabled":false,"cost":0}},
          "votes":{"total":25},
          "choices":[
            {"choice_id":"choice-a","title":"Malenia","votes":{"total":16,"base":16}},
            {"choice_id":"","title":"Radahn","votes":{"total":9}},
            {"title":"No id","votes":{"total":0}},
            {"choice_id":"choice-d","title":"  ","votes":{"total":0}}
          ]
        }}}
        """.trimIndent()
    )

    @Test fun `each choice keeps its id and a blank or missing id stays empty`() {
        val poll = PubSubUtils.onPollUpdate(update)!!
        assertEquals("poll-1", poll.id)
        assertEquals(25, poll.totalVotes)
        // A choice without a title is dropped, as before.
        assertEquals(listOf("Malenia", "Radahn", "No id"), poll.choices!!.map { it.title })
        assertEquals(listOf("choice-a", null, null), poll.choices!!.map { it.id })
        assertEquals(listOf(16, 9, 0), poll.choices!!.map { it.totalVotes })
    }

    @Test fun `a null choice id is no id`() {
        val poll = PubSubUtils.onPollUpdate(
            JSONObject("""{"data":{"poll":{"poll_id":"p","choices":[{"choice_id":null,"title":"A"}]}}}""")
        )!!
        assertNull(poll.choices!!.single().id)
    }
}
