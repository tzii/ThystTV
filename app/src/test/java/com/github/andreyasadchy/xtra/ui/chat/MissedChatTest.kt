package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedChatTest {
    private val store = ChatMessageStore(limit = 6)
    private val missed = MissedChat()
    private val moderation = ChatModeration()
    private val rules = ChatMessageMatcher("friend", "good game")

    private fun line(id: Int, name: String = "friend", text: String = "hello") =
        ChatMessage(id = "$id", userId = name, userLogin = name, message = text, timestamp = id.toLong())

    private fun collect(through: Long? = null) =
        missed.collect(store.messages, moderation, through, rules::matchesChatLine)

    @Test fun `burst eviction and overlapping history keep one match per stable ID across rotation`() {
        repeat(200) { store.append(line(it)) }
        store.drain()
        assertEquals((194..199).map { "$it" }, collect().map { it.row.id })
        store.append(line(199))
        store.drain()
        val rotated = MissedChat().collect(store.messages, moderation, matchesRule = rules::matchesChatLine)
        assertEquals(collect(), rotated)
        assertEquals(5, rotated.size)
        assertEquals(null, rotated.last().after)
        store.clear()
        store.append(line(300))
        store.prepend(listOf(line(299), line(300)))
        store.drain()
        assertEquals(listOf("299", "300"), collect().map { it.row.id })
    }

    @Test fun `moderation removes matches and context even when no notice is shown`() {
        store.append(line(1, "other"))
        store.append(line(2))
        store.append(line(3, "other", "Good game!"))
        store.append(line(4))
        store.drain()
        moderation.delete("2")
        val first = collect().first()
        assertEquals("3", first.row.id)
        assertEquals("1", first.before?.id)
        assertEquals("4", first.after?.id)
        moderation.clear(ChatMessage(userId = "friend", timestamp = 4))
        assertEquals(null, collect().single().after)
        moderation.clear(ChatMessage(userLogin = "OTHER", timestamp = 3))
        assertTrue(collect().isEmpty())
        store.append(line(5))
        store.drain()
        assertEquals("5", collect().single().row.id)
        moderation.clear(ChatMessage(timestamp = 5))
        assertTrue(collect().isEmpty())
    }

    @Test fun `live moderation forgets obsolete entries but protects retained queued and recent rows`() {
        val live = ChatModeration(store, recentLimit = 3)
        store.append(line(10))
        store.append(line(11, "MiXeD"))
        store.drain()
        store.append(line(12))
        live.delete("10")
        live.clear(ChatMessage(userLogin = "mixed", timestamp = 11))
        live.delete("12")
        live.clear(ChatMessage(timestamp = 1))
        repeat(100) {
            live.delete("old$it")
            live.clear(ChatMessage(userId = "old$it", timestamp = 20))
        }
        store.drain()
        assertTrue(store.messages.all(live::removed))
        assertTrue(live.removed(line(1, "other")))
        assertTrue(live.removed(ChatMessage(id = "old99", timestamp = 30)))
        assertTrue(live.removed(line(15, "old99")))
        assertTrue(!live.removed(ChatMessage(id = "old0", timestamp = 30)))
        assertTrue(!live.removed(line(15, "old0")))
        assertTrue(!live.removed(line(13, "MIXED")))
    }

    @Test fun `filtered delayed and quoted lines do not enter context`() {
        var clock = 0L
        val delayed = DelayedChat({ clock }, { clock }).apply { delayMs = 500 }
        val filter = ChatDisplayFilter("hidden", "blocked")
        listOf(line(1, "hidden"), line(2, text = "blocked"), line(3),
            ChatMessage(timestamp = 4, systemMsg = "good game", message = "notice"),
            ChatMessage(timestamp = 5, isReply = true, message = "good game")
        ).mapNotNull(filter::visibleLine).forEach { delayed.hold(it) }
        delayed.release().forEach { store.append(it) }
        store.drain()
        assertTrue(collect().isEmpty())
        clock = 500
        delayed.release().forEach { store.append(it) }
        store.drain()
        assertEquals(MissedChat.Match(store.messages.first(), null, null), collect().single())
    }

    @Test fun `rewind excludes live log even when own messages display early and seeks replace history`() {
        var clock = 2000L
        val log = LiveChatLog { 0 }
        val replay = LiveChatReplay(log, { clock }, "friend", { store.append(it) }, { store.clear() })
        log.add(line(1))
        log.add(line(2000))
        replay.step()
        val live = line(4000)
        log.add(live)
        if (replay.showsNow(live)) store.append(live)
        store.append(ChatMessage(userLogin = "friend", message = "without time"))
        store.drain()
        assertEquals(2, collect(clock).size)
        assertEquals(null, collect(clock).last().after)
        clock = 1
        replay.step()
        store.drain()
        assertEquals("1", collect(clock).single().row.id)
        store.clear()
        store.drain()
        assertTrue(collect().isEmpty())
    }

    @Test fun `a quiet rewind releases early highlights on time without waiting for another chat row`() {
        val log = LiveChatLog { 0 }
        var now: Long? = 1000
        var entries = emptyList<MissedChat.Match>()
        fun refresh() {
            entries = missed.collectRewind(store.messages, moderation, now, rules::matchesChatLine)
        }
        val replay = LiveChatReplay(log, {
            if (missed.needsRewindUpdate(now)) refresh()
            now
        }, "friend", { store.append(it) }, { store.clear() })
        replay.step()
        val early = line(2000)
        log.add(early)
        assertTrue(replay.showsNow(early))
        store.append(early)
        store.drain()
        refresh()
        assertTrue(entries.isEmpty())
        assertTrue(!missed.needsRewindUpdate(1999L))
        now = 2000
        replay.step()
        assertTrue(store.drain().isEmpty())
        assertEquals(early, entries.single().row)
        now = 1900 // small backward correction does not rebuild the replay transcript
        replay.step()
        assertTrue(entries.isEmpty())
        now = 2100
        replay.step()
        assertEquals(early, entries.single().row)
        now = null
        replay.step()
        assertTrue(entries.isEmpty())
    }

    @Test fun `a different channel and edited rules never inherit the old session`() {
        moderation.delete("1")
        store.append(line(1))
        store.drain()
        assertTrue(collect().isEmpty())
        val next = ChatModeration()
        assertEquals(1, missed.collect(store.messages, next, matchesRule = rules::matchesChatLine).size)
        missed.invalidate()
        assertTrue(missed.collect(store.messages, next) { false }.isEmpty())
    }
}
