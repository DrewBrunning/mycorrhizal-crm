package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Issue #4326. */
class DataLossGateTest {

    private var risk = DataAtRisk(1, 0, 0)
    private var token: String? = "jwt"
    private var online = true
    private val session = mockk<SessionManager> {
        coEvery { dataAtRisk() } answers { risk }
        coEvery { token() } answers { this@DataLossGateTest.token }
        coEvery { drainOutbox() } returns 0
    }
    private val gate = DataLossGate(session, NetworkStatus { online })

    /** What the action was told each time it ran. */
    private val runs = mutableListOf<Boolean>()

    private suspend fun request(confirmWhenClean: Boolean = false) =
        gate.request(confirmWhenClean) { runs += it }

    @Test
    fun `nothing at risk runs straight away unless a plain confirmation is wanted`() = runTest {
        risk = DataAtRisk(0, 0, 0)

        request()
        assertEquals(listOf(false), runs)
        assertNull(gate.prompt.value)

        request(confirmWhenClean = true)
        assertEquals(listOf(false), runs)
        gate.answer(DataLossChoice.Confirm)
        assertEquals(listOf(false, false), runs)
    }

    @Test
    fun `the action waits for the user`() = runTest {
        request()
        assertEquals(emptyList<Boolean>(), runs)
        assertEquals(risk, gate.prompt.value?.risk)

        gate.answer(DataLossChoice.Confirm)
        gate.answer(DataLossChoice.Confirm)

        assertEquals(listOf(true), runs)
        assertNull(gate.prompt.value)
    }

    @Test
    fun `cancelling runs nothing`() = runTest {
        request()

        gate.answer(DataLossChoice.Cancel)
        gate.answer(DataLossChoice.Confirm)

        assertEquals(emptyList<Boolean>(), runs)
        assertNull(gate.prompt.value)
    }

    @Test
    fun `a second request does not replace the one being asked`() = runTest {
        request()
        gate.request { error("replaced") }

        gate.answer(DataLossChoice.Confirm)

        assertEquals(listOf(true), runs)
    }

    @Test
    fun `an item added while the dialog is open asks again`() = runTest {
        request()
        val first = gate.prompt.value!!
        risk = DataAtRisk(2, 0, 0)

        gate.answer(DataLossChoice.Confirm)

        assertEquals(emptyList<Boolean>(), runs)
        assertEquals(risk, gate.prompt.value?.risk)
        assertNotEquals(first.round, gate.prompt.value?.round)
        gate.answer(DataLossChoice.Confirm)
        assertEquals(listOf(true), runs)
    }

    @Test
    fun `send now drains and recounts, leaving the plain confirmation when nothing is left`() =
        runTest {
            coEvery { session.drainOutbox() } answers {
                risk = DataAtRisk(0, 0, 0)
                0
            }
            request()

            gate.answer(DataLossChoice.SendNow)

            assertEquals(DataAtRisk(0, 0, 0), gate.prompt.value?.risk)
            assertEquals(false, gate.prompt.value?.sending)
            assertEquals(emptyList<Boolean>(), runs)
            gate.answer(DataLossChoice.Confirm)
            assertEquals(listOf(false), runs)
        }

    @Test
    fun `send now shows progress and cannot be confirmed or repeated meanwhile`() = runTest {
        val sent = CompletableDeferred<Unit>()
        coEvery { session.drainOutbox() } coAnswers {
            sent.await()
            1
        }
        request()
        launch { gate.answer(DataLossChoice.SendNow) }
        advanceUntilIdle()

        assertEquals(true, gate.prompt.value?.sending)
        gate.answer(DataLossChoice.Confirm)
        gate.answer(DataLossChoice.SendNow)
        assertEquals(emptyList<Boolean>(), runs)

        sent.complete(Unit)
        advanceUntilIdle()
        assertEquals(false, gate.prompt.value?.sending)
        assertEquals(risk, gate.prompt.value?.risk)
        coVerify(exactly = 1) { session.drainOutbox() }
    }

    @Test
    fun `a dialog cancelled while sending stays closed`() = runTest {
        val sent = CompletableDeferred<Unit>()
        coEvery { session.drainOutbox() } coAnswers {
            sent.await()
            1
        }
        request()
        launch { gate.answer(DataLossChoice.SendNow) }
        advanceUntilIdle()

        gate.answer(DataLossChoice.Cancel)
        sent.complete(Unit)
        advanceUntilIdle()

        assertNull(gate.prompt.value)
    }

    @Test
    fun `send now needs a session, a network and something that can be sent`() = runTest {
        suspend fun canSend(): Boolean {
            gate.cancel()
            request(confirmWhenClean = true)
            return gate.prompt.value!!.canSend
        }
        assertEquals(true, canSend())
        risk = DataAtRisk(0, 1, 0)
        assertEquals(true, canSend())
        risk = DataAtRisk(0, 0, 3)
        assertEquals(false, canSend())
        risk = DataAtRisk(1, 0, 0)
        online = false
        assertEquals(false, canSend())
        online = true
        token = null
        assertEquals(false, canSend())
    }
}
