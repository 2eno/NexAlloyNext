package io.github.nexalloy.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ComputeCheckMessageTest {

    private val ok = Result.success(Unit)
    private val fail = Result.failure<Unit>(IllegalStateException("network error"))

    @Test
    fun everythingSuccessfulWithoutUpdatesIsUpToDate() {
        val messages = checkMessages(ok, listOf("A" to ok, "B" to ok), hasUpdates = false)
        assertEquals(listOf<CheckMessage>(CheckMessage.UpToDate), messages)
    }

    @Test
    fun everythingSuccessfulWithUpdatesHasNoMessage() {
        val messages = checkMessages(ok, listOf("A" to ok), hasUpdates = true)
        assertEquals(emptyList(), messages)
    }

    @Test
    fun appCheckFailureKeepsItsError() {
        val messages = checkMessages(fail, listOf("A" to ok), hasUpdates = false)
        assertEquals(listOf<CheckMessage>(CheckMessage.AppFailed("network error")), messages)
    }

    @Test
    fun oneFailedSourceIsNamed() {
        val messages = checkMessages(ok, listOf("A" to ok, "B" to fail), hasUpdates = false)
        assertEquals(listOf<CheckMessage>(CheckMessage.SourcesFailed(listOf("B"))), messages)
    }

    @Test
    fun allFailedSourcesAreNamed() {
        val messages = checkMessages(ok, listOf("A" to fail, "B" to fail), hasUpdates = false)
        assertEquals(listOf<CheckMessage>(CheckMessage.SourcesFailed(listOf("A", "B"))), messages)
    }

    @Test
    fun failedSourceIsReportedWhenAnotherHasAnUpdate() {
        val messages = checkMessages(ok, listOf("A" to ok, "B" to fail), hasUpdates = true)
        assertEquals(listOf<CheckMessage>(CheckMessage.SourcesFailed(listOf("B"))), messages)
    }

    @Test
    fun appAndSourceFailuresAreBothReported() {
        val messages = checkMessages(fail, listOf("A" to fail), hasUpdates = false)
        assertEquals(
            listOf(CheckMessage.AppFailed("network error"), CheckMessage.SourcesFailed(listOf("A"))),
            messages,
        )
    }
}
