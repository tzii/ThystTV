package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.Game
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class VodChapterTest {
    @Test fun followsBothDirectionsAtTheExactChapterBoundary() {
        val first = Game(id = "1", name = "First", vodPosition = 0, vodDuration = 11_672_000)
        val second = Game(id = "2", name = "Second", vodPosition = 11_672_000)
        val games = listOf(second, first)
        assertSame(first, vodChapterAt(games, 11_671_999))
        assertSame(second, vodChapterAt(games, 11_672_000))
        assertSame(second, vodChapterAt(games, 11_680_000))
        assertSame(first, vodChapterAt(games, 0))
    }

    @Test fun missingLabelsInvalidStartsAndGapsCannotLinkToAnEarlierGame() {
        val first = Game(name = "First", vodPosition = 50, vodDuration = 100)
        val games = listOf(Game(name = "Invalid", vodPosition = -1), Game(name = "Missing"), first,
            Game(name = "Next", vodPosition = 200), Game(name = " ", vodPosition = 300))
        assertNull(vodChapterAt(games, 49))
        assertSame(first, vodChapterAt(games, 149))
        assertNull(vodChapterAt(games, 150))
        assertNull(vodChapterAt(games, 350))
        assertNull(vodChapterAt(emptyList(), 0))
    }
}
