package com.github.andreyasadchy.xtra.ui.chat

import android.app.Application
import android.os.Looper
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.time.Duration

/** Reads real chat files through the view model, as playing a download does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class VodChatFileTest {
    private val context = RuntimeEnvironment.getApplication()
    private val model = ChatViewModel(context, mock(), mock(), mock(), mock(), null, Json, mock())
    private val search = model.vodChat.search.apply {
        spoilerLimitMs = { null }
        durationMs = { 600_000 }
    }

    private fun open(content: String?) {
        val file = File(context.cacheDir, "chat.json")
        if (content == null) file.delete() else file.writeText(content)
        model.startReplayChat(null, 0, file.path, { 0L }, { 1f }, null, null)
        waitFor(attempts = 40) { search.archive.value != null && model.vodChat.updates.value != null }
    }

    private fun waitFor(attempts: Int = 300, condition: () -> Boolean) {
        repeat(attempts) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (condition()) return
            Thread.sleep(10)
        }
    }

    private fun find(query: String): List<VodChatHit> {
        search.setQuery(query)
        waitFor { !search.state.value.searching }
        return search.state.value.hits
    }

    private fun comment(id: Int, second: Int, login: String, text: String) =
        """{"id":"$id","commenter":{"id":"$id","login":"$login","displayName":"$login"},"contentOffsetSeconds":$second,""" +
            """"message":{"fragments":[{"text":"$text"}],"userBadges":[]}}"""

    @Test fun `a partial VoD is searched on its own timeline and respects the display filters`() {
        context.prefs().edit { putString(C.CHAT_FILTER_USERS, "hidden_user") }
        open("""{"video":{"id":"1"},"startTime":3600,"comments":[${listOf(
            comment(1, 3600, "rowan", "opening goal"),
            comment(2, 3725, "hidden_user", "goal"),
            comment(3, 3750, "lee", "second goal"),
        ).joinToString(",")}]}""")
        assertEquals(listOf(0L, 150_000L), find("goal").map { it.positionMs })
        assertEquals(1, model.vodChat.updates.value!!.activity.count(150))
        context.prefs().edit { putString(C.CHAT_FILTER_USERS, null) }
        waitFor { search.state.value.hits.size == 3 }
        assertEquals(listOf(0L, 125_000L, 150_000L), search.state.value.hits.map { it.positionMs })
    }

    @Test fun `a stream recording is searched on its own timeline without deleted messages`() {
        fun privmsg(id: String, time: Long, text: String) =
            "@display-name=Rowan;id=$id;tmi-sent-ts=$time;user-id=7 :rowan!rowan@rowan.tmi.twitch.tv PRIVMSG #channel :$text"
        val start = 1_767_225_600_000 // 2026-01-01T00:00:00Z
        open("""{"liveStartTime":"2026-01-01T00:00:00Z","liveComments":[${listOf(
            privmsg("a", start + 30_000, "kept line"),
            privmsg("b", start + 40_000, "deleted line"),
            "@login=rowan;target-msg-id=b;tmi-sent-ts=${start + 41_000} :tmi.twitch.tv CLEARMSG #channel :deleted line",
            privmsg("c", start + 50_000, "deleted PRIVMSG line"),
            "@login=rowan;target-msg-id=c;tmi-sent-ts=${start + 51_000} :tmi.twitch.tv CLEARMSG #channel :deleted PRIVMSG line",
            privmsg("d", start + 60_000, "deleted USERNOTICE line"),
            "@login=rowan;target-msg-id=d;tmi-sent-ts=${start + 61_000} :tmi.twitch.tv CLEARMSG #channel :deleted USERNOTICE line",
        ).joinToString(",") { "\"$it\"" }}]}""")
        assertEquals(listOf(VodChatHit(30_000, "Rowan", "kept line")), find("line"))
    }

    @Test fun `missing, empty and damaged files offer no search or heatmap`() {
        for (content in listOf(null, "", "{}", """{"startTime":0,"comments":[]}""", """{"startTime":0,"comments":[{"id":"1","comm""", "\u0000\u0001not json")) {
            open(content)
            assertNull("For $content", search.archive.value)
            assertNull("For $content", model.vodChat.updates.value)
            assertTrue(find("a").isEmpty())
        }
    }

    @Test fun `returning to the player with the file gone keeps the chat that was read`() {
        open("""{"startTime":0,"comments":[${comment(1, 5, "rowan", "goal")}]}""")
        open(null)
        assertNotNull(search.archive.value)
        assertEquals(1, find("goal").size)
    }
}
