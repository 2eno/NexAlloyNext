package io.github.nexalloy.morphe

/**
 * Finds the instruction index matched by each filter, in order.
 *
 * If a later filter cannot be matched, the search starts over from the next possible
 * match of the first filter.
 *
 * @param instructionCount Number of instructions of the method.
 * @param locations The location of each filter.
 * @param matches Whether the filter at `filterIndex` matches the instruction at `instructionIndex`.
 *                Only called for indices the filter location accepts.
 * @return The matched instruction index of each filter, or null if the filters do not match
 *         or `locations` is empty.
 */
internal fun findInstructionIndices(
    instructionCount: Int,
    locations: List<InstructionLocation>,
    matches: (filterIndex: Int, instructionIndex: Int) -> Boolean
): List<Int>? {
    if (locations.isEmpty()) return null

    val matchedIndices = ArrayList<Int>(locations.size)
    var firstInstructionIndex = 0

    firstFilterLoop@ while (true) {
        var lastMatchIndex = -1
        var subIndex = firstInstructionIndex
        matchedIndices.clear()

        for (filterIndex in locations.indices) {
            val location = locations[filterIndex]
            var instructionsMatched = false

            while (subIndex < instructionCount) {
                // An invalid index does not end the search, since later indices can be valid.
                if (location.indexIsValidForMatching(lastMatchIndex, subIndex) &&
                    matches(filterIndex, subIndex)
                ) {
                    lastMatchIndex = subIndex
                    matchedIndices += subIndex
                    instructionsMatched = true
                    subIndex++
                    break
                }
                subIndex++
            }

            if (!instructionsMatched) {
                if (filterIndex == 0) {
                    return null // First filter has no more matches to start from.
                }

                // Try again with the first filter, starting from
                // the next possible first filter index.
                firstInstructionIndex = matchedIndices.first() + 1
                continue@firstFilterLoop
            }
        }

        // All instruction filters matches.
        return matchedIndices
    }
}
