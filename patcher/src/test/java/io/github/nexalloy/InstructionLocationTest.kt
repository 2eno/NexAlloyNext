package io.github.nexalloy

import io.github.nexalloy.morphe.InstructionLocation
import io.github.nexalloy.morphe.InstructionLocation.MatchAfterAnywhere
import io.github.nexalloy.morphe.InstructionLocation.MatchAfterAtLeast
import io.github.nexalloy.morphe.InstructionLocation.MatchAfterImmediately
import io.github.nexalloy.morphe.InstructionLocation.MatchAfterRange
import io.github.nexalloy.morphe.InstructionLocation.MatchAfterWithin
import io.github.nexalloy.morphe.InstructionLocation.MatchFirst
import io.github.nexalloy.morphe.findInstructionIndices
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class InstructionLocationTest {

    /** Each character is an instruction, matched by the filter with the same character. */
    private fun search(instructions: String, vararg filters: Pair<Char, InstructionLocation>) =
        findInstructionIndices(instructions.length, filters.map { it.second }) { filter, index ->
            instructions[index] == filters[filter].first
        }

    @Test
    fun `MatchAfterAnywhere matches any later index`() {
        assertEquals(listOf(1, 4), search(".a..b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterAnywhere()))
    }

    @Test
    fun `MatchFirst matches index 0`() {
        assertEquals(listOf(0), search("a..", 'a' to MatchFirst()))
    }

    @Test
    fun `MatchFirst rejects a later index`() {
        assertNull(search(".a", 'a' to MatchFirst()))
    }

    @Test
    fun `MatchFirst cannot be used after the first filter`() {
        assertFailsWith<IllegalArgumentException> {
            search("ab", 'a' to MatchAfterAnywhere(), 'b' to MatchFirst())
        }
    }

    @Test
    fun `MatchAfterImmediately matches only the next index`() {
        assertEquals(listOf(0, 1), search("ab", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterImmediately()))
        assertNull(search("a.b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterImmediately()))
    }

    @Test
    fun `MatchAfterImmediately cannot be used for the first filter`() {
        assertFailsWith<IllegalArgumentException> { search("a", 'a' to MatchAfterImmediately()) }
    }

    @Test
    fun `MatchAfterWithin matches up to the maximum distance`() {
        assertEquals(listOf(0, 3), search("a..b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterWithin(2)))
        assertNull(search("a...b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterWithin(2)))
    }

    @Test
    fun `MatchAfterAtLeast matches a valid later index`() {
        // The 'b' at index 2 is too close to 'a'.
        assertEquals(listOf(0, 4), search("a.b.b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterAtLeast(2)))
    }

    @Test
    fun `MatchAfterAtLeast on the first filter starts at the given index`() {
        assertEquals(listOf(2), search("aaa", 'a' to MatchAfterAtLeast(2)))
    }

    @Test
    fun `MatchAfterRange matches a valid later index`() {
        assertEquals(listOf(0, 4), search("ab..b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterRange(2, 4)))
    }

    @Test
    fun `MatchAfterRange rejects an index beyond its maximum`() {
        assertEquals(listOf(0, 5), search("a....b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterRange(2, 4)))
        assertNull(search("a.....b", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterRange(2, 4)))
    }

    @Test
    fun `backtracks to a later match of the first filter`() {
        assertEquals(listOf(3, 4), search("a..ab", 'a' to MatchAfterAnywhere(), 'b' to MatchAfterImmediately()))
    }

    @Test
    fun `empty filter list does not match`() {
        assertNull(search("a"))
    }
}
