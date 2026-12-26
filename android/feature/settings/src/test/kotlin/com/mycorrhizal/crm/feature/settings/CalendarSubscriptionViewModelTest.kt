package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.feature.settings.FakeCalendarSyncServer.Companion.home
import com.mycorrhizal.crm.feature.settings.FakeCalendarSyncServer.Companion.team
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.timeout
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #4036: the calendar half behaves like the contact half after #3980 and #4038. */
class CalendarSubscriptionViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    private val CalendarSyncViewModel.state get() = uiState.value

    private val CalendarSyncViewModel.names get() = state.calendars.map { it.name }

    private fun TestScope.opened(server: FakeCalendarSyncServer) =
        server.viewModel().also { advanceUntilIdle() }

    private fun formOf(calendar: CalendarSubscription) = CalendarSubscriptionInput(
        name = calendar.name,
        url = calendar.url,
        username = calendar.username,
        password = "",
        clearPassword = false,
        syncEnabled = calendar.syncEnabled,
        pastDays = 5,
        futureDays = 10
    )

    private val newCalendar = CalendarSubscriptionInput(
        name = "Club",
        url = "https://example.com/club.ics",
        username = "",
        password = "",
        clearPassword = false,
        syncEnabled = true,
        pastDays = 5,
        futureDays = 10
    )

    private fun TestScope.add(vm: CalendarSyncViewModel, form: CalendarSubscriptionInput) {
        vm.openCalendarEditor(null)
        vm.saveCalendar(form)
        advanceUntilIdle()
    }

    /** Saves [form] with the answer lost, leaving the form open. */
    private fun TestScope.lostAdd(server: FakeCalendarSyncServer): CalendarSyncViewModel {
        val vm = opened(server)
        server.lostAnswer = timeout()
        // The list read after the lost add fails too, so the row is not found yet.
        server.listError = noConnection()
        add(vm, newCalendar)
        server.lostAnswer = null
        server.listError = null
        return vm
    }

    /** Saves [form] with the answer lost and holds the read that follows. */
    private fun TestScope.holdRereadOf(
        server: FakeCalendarSyncServer,
        vm: CalendarSyncViewModel,
        form: CalendarSubscriptionInput
    ): CompletableDeferred<Unit> {
        server.lostAnswer = timeout()
        val gate = CompletableDeferred<Unit>()
        server.listGate = gate
        vm.saveCalendar(form)
        runCurrent()
        server.listGate = null
        server.lostAnswer = null
        return gate
    }

    // --- The form --------------------------------------------------------------------------------

    @Test
    fun `the form stays open until the save is answered`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        val gate = CompletableDeferred<Unit>()
        server.saveGate = gate

        add(vm, newCalendar)

        assertEquals(true, vm.state.calendarEditor?.isSaving)
        vm.closeCalendarEditor()
        assertNotNull("closing would lose a late refusal", vm.state.calendarEditor)
        vm.saveCalendar(newCalendar)
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.calendarEditor)
        assertEquals(1, server.creates.size)
        assertEquals(listOf("Team", "Club"), vm.names)
    }

    @Test
    fun `a refused save keeps the form open with the error`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.createError = ApiError.Client(409, "limit")

        add(vm, newCalendar)

        assertTrue(vm.state.calendarEditor?.error is ApiError.Client)
        assertEquals(false, vm.state.calendarEditor?.isSaving)
        assertEquals(true, vm.state.calendarEditor?.canClose)
    }

    @Test
    fun `an added calendar whose answer is lost is found again and not added twice`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.lostAnswer = timeout()

        add(vm, newCalendar)

        assertNull(vm.state.calendarEditor)
        assertEquals(listOf("Team", "Club"), vm.names)
        assertEquals(1, server.creates.size)
        assertEquals(listOf(2), server.syncs)
    }

    @Test
    fun `saving again after a lost answer looks before it adds`() = test {
        val server = FakeCalendarSyncServer()
        val vm = lostAdd(server)

        vm.saveCalendar(newCalendar.copy(name = "Pals", password = "p", pastDays = 7))
        advanceUntilIdle()

        assertEquals(1, server.creates.size)
        assertEquals(listOf("Team", "Pals"), server.calendars.map { it.name })
        assertEquals(7, server.updates.single().input.pastDays)
        assertNull(server.updates.single().input.clearPassword)
        assertNull(vm.state.calendarEditor)
    }

    @Test
    fun `a password removed before saving again is removed on the server`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        val protected = newCalendar.copy(username = "drew", password = "p")
        server.lostAnswer = timeout()
        server.listError = noConnection()
        add(vm, protected)
        server.lostAnswer = null
        server.listError = null

        vm.saveCalendar(protected.copy(password = ""))
        advanceUntilIdle()

        assertEquals(true, server.updates.single().input.clearPassword)
        assertEquals(1, server.creates.size)
    }

    @Test
    fun `a refused or lost correction keeps the form open and adds nothing`() = test {
        val server = FakeCalendarSyncServer()
        val vm = lostAdd(server)
        server.updateError = ApiError.Client(400, "no")

        vm.saveCalendar(newCalendar.copy(name = "Pals"))
        advanceUntilIdle()
        assertTrue(vm.state.calendarEditor?.error is ApiError.Client)

        server.updateError = null
        server.lostAnswer = timeout()
        vm.saveCalendar(newCalendar.copy(name = "Pals"))
        advanceUntilIdle()
        assertTrue(vm.state.calendarEditor?.error is ApiError.Timeout)
        server.lostAnswer = null
        vm.saveCalendar(newCalendar.copy(name = "Mates"))
        advanceUntilIdle()

        assertEquals(1, server.creates.size)
        assertEquals(listOf("Team", "Mates"), server.calendars.map { it.name })
    }

    @Test
    fun `an add is not sent while the list has never been read`() = test {
        val server = FakeCalendarSyncServer()
        server.listError = noConnection()
        val vm = opened(server)

        add(vm, newCalendar)

        assertEquals(0, server.creates.size)
        assertTrue(vm.state.calendarEditor?.error is ApiError.Network)
    }

    @Test
    fun `an add closed before it was found is not added twice`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        vm.openCalendarEditor(null)
        val gate = holdRereadOf(server, vm, newCalendar)
        assertEquals(true, vm.state.calendarEditor?.canClose)
        vm.closeCalendarEditor()
        gate.complete(Unit)
        advanceUntilIdle()

        add(vm, newCalendar)

        assertEquals(1, server.creates.size)
        assertEquals(listOf("Team", "Club"), server.calendars.map { it.name })
    }

    @Test
    fun `a late read of an earlier edit leaves the next form alone`() = test {
        val server = FakeCalendarSyncServer(listOf(team(), home()))
        val vm = opened(server)
        vm.openCalendarEditor(team())
        val gate = holdRereadOf(server, vm, formOf(team()))
        vm.closeCalendarEditor()
        vm.openCalendarEditor(home())
        val second = vm.state.calendarEditor

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(second, vm.state.calendarEditor)
    }

    @Test
    fun `an edit whose answer is lost shows what the server has now`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.lostAnswer = timeout()

        vm.openCalendarEditor(team())
        vm.saveCalendar(formOf(team()).copy(name = "Renamed"))
        advanceUntilIdle()

        assertEquals(listOf("Renamed"), vm.names)
        assertEquals("Renamed", vm.state.calendarEditor?.subscription?.name)
        assertTrue(vm.state.calendarEditor?.error is ApiError.Timeout)
    }

    @Test
    fun `the list read after an unanswered add is bounded`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        vm.openCalendarEditor(null)
        holdRereadOf(server, vm, newCalendar)
        val start = currentTime

        advanceTimeBy(29_999)
        runCurrent()
        assertEquals(true, vm.state.calendarEditor?.isSaving)
        advanceTimeBy(2)
        runCurrent()

        assertEquals(false, vm.state.calendarEditor?.isSaving)
        assertTrue(vm.state.calendarListFailed)
        assertTrue(currentTime - start <= 30_001)
    }

    // --- Deleting --------------------------------------------------------------------------------

    @Test
    fun `a delete whose answer is lost removes the row without an error`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.lostAnswer = timeout()

        vm.delete(team())
        advanceUntilIdle()

        assertEquals(emptyList<String>(), vm.names)
        assertNull(vm.state.error)
    }

    @Test
    fun `a failed delete keeps the calendar and can be repeated`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.deleteError = serverError()

        vm.delete(team())
        advanceUntilIdle()

        assertEquals(listOf("Team"), vm.names)
        assertTrue(vm.state.error is ApiError.Server)
        assertTrue(vm.state.deletingIds.isEmpty())
    }

    @Test
    fun `a refused delete keeps the calendar and shows why`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.deleteError = ApiError.Client(403, "no")

        vm.delete(team())
        advanceUntilIdle()

        assertEquals(listOf("Team"), vm.names)
        assertTrue(vm.state.error is ApiError.Client)
        assertEquals(1, server.lists)
    }

    @Test
    fun `a double tap on Delete sends one request`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.deleteGate = CompletableDeferred()

        vm.delete(team())
        vm.delete(team())
        advanceUntilIdle()

        assertEquals(listOf(1), server.deletes)
        assertEquals(setOf(1), vm.state.deletingIds)
    }

    @Test
    fun `deleting one that was deleted elsewhere removes it without an error`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.deleteElsewhere(1)

        vm.delete(team())
        advanceUntilIdle()

        assertEquals(emptyList<String>(), vm.names)
        assertNull(vm.state.error)
    }

    // --- Overlapping reads -----------------------------------------------------------------------

    @Test
    fun `a list read before a delete does not bring the row back`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        val gate = CompletableDeferred<Unit>()
        server.listGate = gate
        vm.load()
        runCurrent()
        server.listGate = null

        vm.delete(team())
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(emptyList<String>(), vm.names)
    }

    @Test
    fun `a list read before an add does not drop the new row`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        val gate = CompletableDeferred<Unit>()
        server.listGate = gate
        vm.load()
        runCurrent()
        server.listGate = null

        add(vm, newCalendar)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("Team", "Club"), vm.names)
    }

    @Test
    fun `a failed calendar read does not replace a newer action error`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        val gate = CompletableDeferred<Unit>()
        server.listError = noConnection()
        server.listGate = gate
        vm.load()
        runCurrent()
        server.listGate = null
        server.deleteError = serverError()
        vm.delete(team())
        runCurrent()

        server.listError = null
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue("was ${vm.state.error}", vm.state.error is ApiError.Server)
    }

    @Test
    fun `a failed list read is remembered after the error is cleared`() = test {
        val server = FakeCalendarSyncServer(emptyList())
        server.listError = noConnection()
        val vm = opened(server)

        vm.onErrorShown()

        assertTrue(vm.state.calendarListFailed)
        server.listError = null
        vm.load()
        advanceUntilIdle()
        assertEquals(false, vm.state.calendarListFailed)
    }

    // --- Syncing ---------------------------------------------------------------------------------

    @Test
    fun `a running sync is not started again, and other calendars are free`() = test {
        val server = FakeCalendarSyncServer(listOf(team(), home()))
        val vm = opened(server)
        server.syncGate = CompletableDeferred()

        vm.sync(team())
        vm.sync(team())
        vm.sync(home())
        advanceUntilIdle()

        assertEquals(listOf(1, 2), server.syncs)
    }

    @Test
    fun `a sync without an answer is marked as possibly still running`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.syncError = timeout()

        vm.sync(team())
        advanceUntilIdle()

        assertEquals("Team", vm.state.unconfirmedCalendarSyncName)
        vm.load()
        advanceUntilIdle()
        assertNull(vm.state.unconfirmedCalendarSyncName)
    }

    @Test
    fun `a sync the server refused is not marked as still running`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        server.syncError = serverError()

        vm.sync(team())
        advanceUntilIdle()

        assertNull(vm.state.unconfirmedCalendarSyncName)
    }

    @Test
    fun `sync counts name their calendar and go when it changes`() = test {
        val server = FakeCalendarSyncServer()
        val vm = opened(server)
        vm.sync(team())
        advanceUntilIdle()
        assertEquals("Team", vm.state.lastSyncName)

        vm.delete(team())
        advanceUntilIdle()

        assertNull(vm.state.lastSyncResult)
    }
}
