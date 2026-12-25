package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.ALL
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.exclude
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.family
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.friends
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.include
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.manyCircles
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeBirthdayFilterServer.Companion.work
import com.mycorrhizal.crm.model.network.BirthdayFilter
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #3899: whose birthdays are listed. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class BirthdayFilterViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished. */
    private fun TestScope.opened(server: FakeBirthdayFilterServer): BirthdayFilterViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.save(vm: BirthdayFilterViewModel) {
        vm.save()
        advanceUntilIdle()
    }

    private val BirthdayFilterViewModel.state get() = uiState.value

    private fun BirthdayFilterViewModel.toggle(vararg circles: Circle) =
        circles.forEach { toggleCircle(it.id) }

    private fun assertShows(vm: BirthdayFilterViewModel, filter: BirthdayFilter) {
        assertEquals(filter.mode, vm.state.mode)
        assertEquals(filter.circleIds.toSet(), vm.state.selectedIds)
    }

    /** The one filter sent, whatever the order of its circles. */
    private fun assertSent(server: FakeBirthdayFilterServer, filter: BirthdayFilter) = assertEquals(
        listOf(filter),
        server.saves.map { it.copy(circleIds = it.circleIds.sorted()) }
    )

    /** Save is disabled, and calling it anyway sends nothing. */
    private fun TestScope.assertCannotSave(
        vm: BirthdayFilterViewModel,
        server: FakeBirthdayFilterServer
    ) {
        assertFalse("Save is enabled", vm.state.canSave)
        val before = server.saves.toList()
        save(vm)
        assertEquals("something was sent", before, server.saves)
    }

    // --- Loading ---------------------------------------------------------------------------------

    @Test
    fun `opening shows the saved filter and every circle`() = test {
        val server = FakeBirthdayFilterServer(exclude(family, work))
        val vm = opened(server)

        assertShows(vm, exclude(family, work))
        assertEquals(listOf(family, friends, work), vm.state.circles)
        assertFalse(vm.state.isLoading)
        assertFalse(vm.state.isSaving)
        assertNull(vm.state.loadError)
        assertNull(vm.state.saveError)
        assertNull("nothing was saved yet", vm.state.messageRes)
        assertEquals("opening only reads", emptyList<BirthdayFilter>(), server.saves)
    }

    @Test
    fun `it is loading until both the filter and the circles are there`() = test {
        val filterGate = CompletableDeferred<Unit>()
        val circlesGate = CompletableDeferred<Unit>()
        val lateFilter = FakeBirthdayFilterServer(include(family))
            .apply { this.filterGate = filterGate }
        val lateCircles = FakeBirthdayFilterServer(include(family))
            .apply { this.circlesGate = circlesGate }

        listOf(lateFilter to filterGate, lateCircles to circlesGate).forEach { (server, gate) ->
            val vm = opened(server)
            assertTrue(vm.state.isLoading)
            assertCannotSave(vm, server)

            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.state.isLoading)
            assertShows(vm, include(family))
            assertEquals(3, vm.state.circles.size)
        }
    }

    @Test
    fun `TC8 all 150 circles can be selected`() = test {
        val circles = manyCircles(150)
        val server = FakeBirthdayFilterServer(circles = circles)
        val vm = opened(server)
        assertEquals(circles, vm.state.circles)

        vm.setMode("include")
        circles.forEach { vm.toggle(it) }
        save(vm)

        assertSent(server, BirthdayFilter("include", circles.map { it.id }.sorted()))
        assertNull(vm.state.saveError)
    }

    /** Without the saved filter, "All contacts" would be a guess; without the circles, no choice. */
    private fun TestScope.assertFailedLoad(
        error: ApiError,
        fail: FakeBirthdayFilterServer.(ApiError?) -> Unit
    ) {
        val server = FakeBirthdayFilterServer(include(family)).apply { fail(error) }
        val vm = opened(server)

        assertSame(error, vm.state.loadError)
        assertFalse(vm.state.isLoading)
        vm.setMode("all")
        assertCannotSave(vm, server)

        server.fail(null)
        vm.load()
        advanceUntilIdle()

        assertNull(vm.state.loadError)
        assertShows(vm, include(family))
        assertEquals(3, vm.state.circles.size)
    }

    @Test
    fun `a filter that does not load is an error with nothing to save, until a retry works`() =
        test {
            assertFailedLoad(serverError()) { filterError = it }
            assertFailedLoad(noConnection()) { filterError = it }
        }

    @Test
    fun `circles that do not load are an error with nothing to save, until a retry works`() = test {
        assertFailedLoad(serverError()) { circlesError = it }
        assertFailedLoad(noConnection()) { circlesError = it }
    }

    // --- Saving a selection ----------------------------------------------------------------------

    @Test
    fun `TC2 picking include and two of three circles sends them and reopens the same`() = test {
        val server = FakeBirthdayFilterServer()
        val vm = opened(server)

        vm.setMode("include")
        vm.toggle(friends, family)
        assertTrue(vm.state.canSave)
        save(vm)

        assertSent(server, include(family, friends))
        assertShows(vm, include(family, friends))
        assertEquals(R.string.settings_birthday_filter_save_success, vm.state.messageRes)
        assertNull(vm.state.saveError)
        assertFalse(vm.state.isSaving)

        assertShows(opened(server), include(family, friends))
    }

    @Test
    fun `an exclude filter is sent as exclude`() = test {
        val server = FakeBirthdayFilterServer()
        val vm = opened(server)

        vm.setMode("exclude")
        vm.toggle(work)
        save(vm)

        assertSent(server, exclude(work))
        assertShows(opened(server), exclude(work))
    }

    @Test
    fun `switching between include and exclude keeps the circles`() = test {
        val server = FakeBirthdayFilterServer(include(family, work))
        val vm = opened(server)

        vm.setMode("exclude")

        assertShows(vm, exclude(family, work))
        assertTrue(vm.state.canSave)
        save(vm)
        assertSent(server, exclude(family, work))
    }

    @Test
    fun `what the server stored is shown, not what was sent`() = test {
        val server = FakeBirthdayFilterServer().apply { storedInstead = exclude(work) }
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)

        save(vm)

        assertSent(server, include(family))
        assertShows(vm, exclude(work))
        assertCannotSave(vm, server)
    }

    // --- No circle selected ----------------------------------------------------------------------

    @Test
    fun `TC3 include and exclude without a circle cannot be saved`() = test {
        listOf("include", "exclude").forEach { mode ->
            val server = FakeBirthdayFilterServer()
            val vm = opened(server)

            vm.setMode(mode)
            assertCannotSave(vm, server)

            vm.toggle(family)
            assertTrue(vm.state.canSave)
            vm.toggle(family)
            assertCannotSave(vm, server)
        }
    }

    @Test
    fun `TC3 unticking the last circle of a saved filter cannot be saved`() = test {
        val server = FakeBirthdayFilterServer(include(family))
        val vm = opened(server)

        vm.toggle(family)

        assertShows(vm, include())
        assertCannotSave(vm, server)
    }

    @Test
    fun `without any circles only all contacts can be chosen`() = test {
        val server = FakeBirthdayFilterServer(circles = emptyList())
        val vm = opened(server)
        assertNull(vm.state.loadError)

        vm.setMode("exclude")
        assertShows(vm, exclude())
        assertCannotSave(vm, server)

        vm.setMode("all")
        assertShows(vm, ALL)
        assertCannotSave(vm, server)
    }

    // --- All contacts ----------------------------------------------------------------------------

    @Test
    fun `TC4 going back to all contacts sends an empty circle list`() = test {
        val server = FakeBirthdayFilterServer(include(family, friends))
        val vm = opened(server)

        vm.setMode("all")
        assertTrue(vm.state.canSave)
        save(vm)

        assertSent(server, ALL)
        assertNull(vm.state.saveError)
        assertShows(opened(server), ALL)
    }

    @Test
    fun `all contacts clears the selection, so going back to include starts empty`() = test {
        val server = FakeBirthdayFilterServer(include(family, friends))
        val vm = opened(server)

        vm.setMode("all")
        assertShows(vm, ALL)
        vm.setMode("include")

        assertShows(vm, include())
        assertCannotSave(vm, server)
    }

    // --- Nothing changed -------------------------------------------------------------------------

    @Test
    fun `TC6 a loaded filter that was not changed cannot be saved`() = test {
        listOf(ALL, include(family, friends), exclude(work)).forEach { saved ->
            val server = FakeBirthdayFilterServer(saved)
            val vm = opened(server)
            assertShows(vm, saved)
            assertCannotSave(vm, server)
        }
    }

    @Test
    fun `TC6 a change that was undone cannot be saved`() = test {
        val server = FakeBirthdayFilterServer(include(family, friends))
        val vm = opened(server)

        vm.toggle(work)
        assertTrue(vm.state.canSave)
        vm.toggle(work)
        assertCannotSave(vm, server)

        vm.setMode("exclude")
        assertTrue(vm.state.canSave)
        vm.setMode("include")
        assertCannotSave(vm, server)
    }

    @Test
    fun `TC6 the saved circles ticked again in another order are not a change`() = test {
        val server = FakeBirthdayFilterServer(include(family, friends))
        val vm = opened(server)

        vm.toggle(family)
        assertTrue(vm.state.canSave)
        vm.toggle(family)

        assertShows(vm, include(family, friends))
        assertCannotSave(vm, server)
    }

    @Test
    fun `after a save there is nothing to save until the next change`() = test {
        val server = FakeBirthdayFilterServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(work, family)
        save(vm)

        assertCannotSave(vm, server)

        vm.toggle(friends)
        assertTrue(vm.state.canSave)
        vm.toggle(friends)
        assertCannotSave(vm, server)
    }

    // --- Failures --------------------------------------------------------------------------------

    @Test
    fun `TC7 a failed save shows the error, keeps the selection and can be tried again`() = test {
        val refused = ApiError.Client(400, FakeBirthdayFilterServer.RAW_SERVER_TEXT)
        listOf(serverError(), noConnection(), refused).forEach { error ->
            val server = FakeBirthdayFilterServer(include(family)).apply { saveError = error }
            val vm = opened(server)
            vm.setMode("exclude")
            vm.toggle(friends)

            save(vm)

            assertSame(error, vm.state.saveError)
            assertNull(vm.state.messageRes)
            assertFalse(vm.state.isSaving)
            assertShows(vm, exclude(family, friends))
            assertTrue("it is still unsaved", vm.state.canSave)

            server.saveError = null
            save(vm)

            assertEquals(2, server.saves.size)
            assertNull(vm.state.saveError)
            assertEquals(R.string.settings_birthday_filter_save_success, vm.state.messageRes)
            assertEquals(exclude(family, friends), server.filter)
        }
    }

    @Test
    fun `an unanswered save leaves the old choice saveable, as the server may hold the new one`() =
        test {
            listOf(
                FakeBirthdayFilterServer.noConnection(),
                FakeBirthdayFilterServer.serverError()
            ).forEach { failure ->
                val server = FakeBirthdayFilterServer()
                val vm = opened(server)
                vm.setMode("include")
                vm.toggle(family)
                server.saveError = failure
                save(vm)

                vm.setMode("all")

                assertTrue("Save is disabled after $failure", vm.state.canSave)
                server.saveError = null
                save(vm)
                assertEquals(ALL, server.saves.last())
                assertFalse(vm.state.canSave)
            }
        }

    @Test
    fun `a refused save stored nothing, so going back to the saved choice is no change`() = test {
        val server = FakeBirthdayFilterServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        server.saveError = ApiError.Client(400, FakeBirthdayFilterServer.RAW_SERVER_TEXT)
        save(vm)

        vm.setMode("all")

        assertFalse(vm.state.canSave)
    }

    @Test
    fun `a failed save does not leave the success text of an earlier one`() = test {
        val server = FakeBirthdayFilterServer(include(family))
        val vm = opened(server)
        vm.toggle(friends)
        save(vm)
        assertEquals(R.string.settings_birthday_filter_save_success, vm.state.messageRes)

        server.saveError = serverError()
        vm.toggle(work)
        save(vm)

        assertNull(vm.state.messageRes)
    }

    @Test
    fun `a mode change or tick is ignored while a save is in flight`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeBirthdayFilterServer(include(family)).apply { saveGate = gate }
        val vm = opened(server)
        vm.toggle(friends)

        save(vm)
        // The gate is still closed, so the save is in flight.
        vm.setMode("all")
        vm.toggle(work)

        assertEquals("include", vm.state.mode)
        assertEquals(setOf(family.id, friends.id), vm.state.selectedIds)
        gate.complete(Unit)
        advanceUntilIdle()

        assertSent(server, include(family, friends))
    }

    @Test
    fun `a second tap on Save sends nothing`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeBirthdayFilterServer(include(family)).apply { saveGate = gate }
        val vm = opened(server)
        vm.toggle(friends)

        // Two taps before anything has run, then one while the request waits for its answer.
        vm.save()
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.isSaving)
        assertCannotSave(vm, server)
        gate.complete(Unit)
        advanceUntilIdle()

        assertSent(server, include(family, friends))
        assertFalse(vm.state.isSaving)
    }

    // --- Saved filters the screen cannot fully show ----------------------------------------------

    private val deletedCircle = Circle(id = "c0-deleted", name = "Deleted")

    @Test
    fun `loading drops a saved circle that no longer exists without counting as a change`() = test {
        val server = FakeBirthdayFilterServer(include(deletedCircle, family))
        val vm = opened(server)

        assertShows(vm, include(family))
        assertCannotSave(vm, server)
    }

    @Test
    fun `switching only the mode does not send a saved circle that no longer exists`() = test {
        val server = FakeBirthdayFilterServer(include(deletedCircle, family))
        val vm = opened(server)

        vm.setMode("exclude")
        assertTrue(vm.state.canSave)
        save(vm)

        assertSent(server, exclude(family))
        assertNull(vm.state.saveError)
    }

    @Test
    fun `a saved circle that no longer exists is not sent with the next change`() = test {
        // The server refuses an unknown circle, and the user has no row to untick it with.
        val server = FakeBirthdayFilterServer(include(deletedCircle, family))
        val vm = opened(server)
        assertNull(vm.state.loadError)
        assertCannotSave(vm, server)

        vm.toggle(friends)
        save(vm)

        assertSent(server, include(family, friends))
        assertNull(vm.state.saveError)
    }

    @Test
    fun `a saved circle that no longer exists does not count as a selected one`() = test {
        val server = FakeBirthdayFilterServer(include(deletedCircle, family))
        val vm = opened(server)

        vm.toggle(family)

        assertEquals("include", vm.state.mode)
        assertCannotSave(vm, server)
    }

    @Test
    fun `an include filter whose circles were all deleted opens without a selection`() = test {
        // The server keeps the mode when the last selected circle is deleted.
        val server = FakeBirthdayFilterServer(include())
        val vm = opened(server)

        assertShows(vm, include())
        assertCannotSave(vm, server)

        vm.toggle(work)
        save(vm)
        assertSent(server, include(work))
    }

    @Test
    fun `a mode from a newer server is not overwritten by opening the screen`() = test {
        val server = FakeBirthdayFilterServer(BirthdayFilter("favorites", listOf(family.id)))
        val vm = opened(server)

        assertNull(vm.state.loadError)
        assertCannotSave(vm, server)

        vm.setMode("all")
        assertTrue("replacing it is a change", vm.state.canSave)
        save(vm)
        assertSent(server, ALL)
    }
}
