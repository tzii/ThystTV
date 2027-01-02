package com.github.andreyasadchy.xtra.ui.player.vodheatmap

import com.github.andreyasadchy.xtra.ui.chat.ChatDisplayFilter
import java.util.BitSet

/**
 * How many chat messages each second of a recording has. It keeps counts and a few sample lines
 * rather than messages, so a whole day of chat stays small.
 *
 * Online replay chat arrives in pages around the viewer's position and can repeat after a seek, so
 * messages are counted once by ID and [isLoaded] tells a quiet second from one never fetched.
 * Not thread-safe: fill it on one thread, then publish it.
 */
internal class VodChatActivity {
    class Sample(val login: String?, val sender: String, val text: String)

    private var counts = IntArray(0)
    private val loaded = BitSet()
    private val seen = LongHashSet()
    private val samples = HashMap<Int, Sample>()

    /** One past the last second with a message. */
    var endSecond = 0
        private set

    /** Marks a stretch as fetched, whether or not anyone wrote in it. Both ends are included. */
    fun markLoaded(fromSecond: Int, toSecond: Int) {
        val from = fromSecond.coerceIn(0, MAX_SECONDS - 1)
        val to = toSecond.coerceIn(0, MAX_SECONDS - 1)
        if (to >= from) loaded.set(from, to + 1)
    }

    /** False when the message is outside any plausible recording or was counted before. */
    fun add(positionMs: Long, id: String?, login: String?, name: String?, text: String): Boolean {
        if (positionMs < 0 || positionMs >= MAX_SECONDS * 1000L) return false
        if (id != null && !seen.add(hash(id))) return false
        val second = (positionMs / 1000).toInt()
        if (second >= counts.size) {
            counts = counts.copyOf(maxOf(second + 1, counts.size * 2, MIN_CAPACITY).coerceAtMost(MAX_SECONDS))
        }
        counts[second]++
        loaded.set(second)
        endSecond = maxOf(endSecond, second + 1)
        val slot = second / SAMPLE_SLOT_SECONDS
        val best = samples[slot]
        if (best == null || sampleScore(text) > sampleScore(best.text)) {
            samples[slot] = Sample(login, name?.takeIf(String::isNotBlank) ?: login.orEmpty(), text)
        }
        return true
    }

    fun count(second: Int): Int = if (second in 0 until endSecond) counts[second] else 0

    fun isLoaded(second: Int): Boolean = loaded[second]

    /** A readable line from these seconds. The filter is checked again: it may have changed since. */
    fun sample(fromSecond: Int, toSecond: Int, filter: ChatDisplayFilter): Sample? =
        (fromSecond.coerceAtLeast(0) / SAMPLE_SLOT_SECONDS..toSecond / SAMPLE_SLOT_SECONDS)
            .mapNotNull(samples::get)
            .filterNot { filter.hidesContent(it.login, it.text) }
            .maxByOrNull { sampleScore(it.text) }

    /** FNV-1a. Message IDs are UUIDs, so 64 bits are plenty to tell them apart. */
    private fun hash(id: String): Long {
        var hash = -0x340d631b7bdddcdbL
        for (char in id) hash = (hash xor char.code.toLong()) * 0x100000001b3L
        return hash
    }

    /** Open addressing over primitives: a busy recording has hundreds of thousands of IDs. */
    private class LongHashSet {
        private var table = LongArray(1024)
        private var size = 0

        fun add(value: Long): Boolean {
            val key = if (value == 0L) 1L else value
            if (!insert(table, key)) return false
            if (++size * 2 > table.size) {
                val next = LongArray(table.size * 2)
                for (old in table) if (old != 0L) insert(next, old)
                table = next
            }
            return true
        }

        private fun insert(into: LongArray, key: Long): Boolean {
            val mask = into.size - 1
            var index = (key xor (key ushr 32)).toInt() and mask
            while (into[index] != 0L) {
                if (into[index] == key) return false
                index = (index + 1) and mask
            }
            into[index] = key
            return true
        }
    }

    companion object {
        /** Twitch ends a broadcast after 48 hours. Anything later is a broken timestamp. */
        const val MAX_SECONDS = 49 * 60 * 60
        private const val MIN_CAPACITY = 3600
        private const val SAMPLE_SLOT_SECONDS = 5
        private const val LONG_LINE = 120

        /** Prefers a sentence over an emote, a command, a link or a wall of pasted text. */
        fun sampleScore(text: String): Int = when {
            text.startsWith("!") || text.startsWith("http", ignoreCase = true) -> 0
            text.length > LONG_LINE -> 1
            else -> 1 + text.length.coerceAtMost(60)
        }
    }
}
