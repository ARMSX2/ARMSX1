package com.armsx2.ui.home

import org.junit.Assert.*
import org.junit.Test

class LetterIndexTest {
    private fun slot(letter: Char) = LetterIndex.LETTERS.indexOf(letter)

    @Test fun titlesFileUnderTheirPlainLetter() {
        assertEquals(slot('C'), LetterIndex.slotOf("crash bandicoot"))
        assertEquals(slot('E'), LetterIndex.slotOf(" \u00c9toile"))
        for (other in listOf("007 Racing", "[Demo]", "\u7247\u795e\u540d", "")) assertEquals(0, LetterIndex.slotOf(other))
    }

    @Test fun eachLetterStartsAtItsFirstGame() {
        val titles = listOf("007", "1Xtreme") + List(10) { "Ape $it" } + List(8) { "Crash $it" } + "\u00c9toile" + "\u7247"
        val starts = LetterIndex.build(titles.map { it.lowercase() })
        assertEquals(0, starts[0])
        assertEquals(2, starts[slot('A')])
        assertEquals(-1, starts[slot('B')])
        assertEquals(12, starts[slot('C')])
        assertEquals(20, starts[slot('E')])
        assertEquals("next letter with games", slot('C'), LetterIndex.resolve(starts, slot('B')))
        assertEquals("nothing after it", slot('E'), LetterIndex.resolve(starts, slot('Z')))
    }

    @Test fun smallLibrariesHaveTheBarButASingleLetterDoesNot() {
        val starts = LetterIndex.build(listOf("crash bandicoot", "crash bash", "mortal kombat 3", "spyro the dragon"))
        assertEquals(listOf(0, 2, 3), listOf('C', 'M', 'S').map { starts[slot(it)] })
        assertTrue(LetterIndex.build(emptyList()).isEmpty())
        assertTrue(LetterIndex.build(listOf("Crash", "CTR")).isEmpty())
        assertTrue(LetterIndex.build(List(40) { "\u7247$it" }).isEmpty())
    }

    @Test fun otherSortOrdersGiveTheSameTitlePositions() {
        val titles = listOf("Spyro", "crash bash", "Mortal Kombat 3", "Crash Bandicoot", "007")
        assertEquals(LetterIndex.build(titles.sortedBy { it.lowercase() }), LetterIndex.build(titles))
        assertEquals(1, LetterIndex.build(titles)[slot('C')])
    }

    @Test fun theShouldersWalkTheLettersThatHaveGames() {
        // 0-1 "#", 2-4 C, 5 M, 6-7 S
        val starts = LetterIndex.build(listOf("007", "1xtreme", "crash", "croc", "ctr", "mk3", "spyro", "spyro 2"))
        assertEquals(listOf(2, 2, 5, 5, 6), listOf(0, 1, 2, 4, 5).map { LetterIndex.step(starts, it, forward = true) })
        assertNull("no letter after S", LetterIndex.step(starts, 7, forward = true))
        assertEquals("first game of its own letter", 2, LetterIndex.step(starts, 4, forward = false))
        assertEquals("then the letter before", 0, LetterIndex.step(starts, 2, forward = false))
        assertNull("nothing before the start", LetterIndex.step(starts, 0, forward = false))
        assertNull(LetterIndex.step(emptyList(), 3, forward = true))
    }

    @Test fun everyHeightReachesEveryLetterAndLabelsStayReadable() {
        for (height in listOf(120f, 280f, 900f)) {
            assertEquals(LetterIndex.LETTERS.indices.toList(),
                (0 until 2700).map { LetterIndex.slotAt(it / 2700f * height, height) }.distinct())
            assertTrue(height / 27 * LetterIndex.labelStep(height, 10f) >= 10f)
        }
        assertEquals(0, LetterIndex.slotAt(-50f, 270f))
        assertEquals(26, LetterIndex.slotAt(999f, 270f))
        assertEquals(1, LetterIndex.labelStep(280f, 10f))
    }
}
