package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.ALL
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.exclude
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.family
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.friends
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.include
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.manyCircles
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.warning
import com.mycorrhizal.crm.feature.settings.FakeCardDavScopeServer.Companion.work
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Issue #3900: which contacts the CardDAV address book serves. TC numbers are the ticket's.
 * Narrowing the scope makes phones delete contacts, so most of this is about what is not sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CardDavSyncScopeViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished. */
    private fun TestScope.opened(server: FakeCardDavScopeServer): CardDavSyncScopeViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.save(vm: CardDavSyncScopeViewModel) {
        vm.save()
        advanceUntilIdle()
    }

    private fun TestScope.confirm(vm: CardDavSyncScopeViewModel) {
        vm.confirmSave()
        advanceUntilIdle()
    }

    private val CardDavSyncScopeViewModel.state get() = uiState.value

    private fun CardDavSyncScopeViewModel.toggle(vararg circles: Circle) =
        circles.forEach { toggleCircle(it.id) }

    private fun assertShows(vm: CardDavSyncScopeViewModel, scope: CardDavSyncScopeInput) {
        assertEquals(scope.mode, vm.state.mode)
        assertEquals(scope.circleIds.toSet(), vm.state.selectedIds)
        assertEquals("default circle", scope.defaultCircleId, vm.state.defaultCircleId)
    }

    private fun assertCounts(vm: CardDavSyncScopeViewModel, inScope: Int, total: Int = 80) =
        assertEquals(inScope to total, vm.state.inScopeCount to vm.state.totalCount)

    /** The scopes sent, whatever the order of their circles. */
    private fun assertSent(server: FakeCardDavScopeServer, vararg scopes: CardDavSyncScopeInput) =
        assertEquals(
            scopes.toList(),
            server.saves.map { it.copy(circleIds = it.circleIds.sorted()) }
        )

    /** Save is disabled, and calling it anyway neither sends nor asks anything. */
    private fun TestScope.assertCannotSave(
        vm: CardDavSyncScopeViewModel,
        server: FakeCardDavScopeServer
    ) {
        assertFalse("Save is enabled", vm.state.canSave)
        val before = server.saves.toList()
        save(vm)
        assertNull("it asks for a confirmation", vm.state.removalCount)
        assertEquals("something was sent", before, server.saves)
    }

    /** The user is asked about [removed] contacts, and nothing more has been sent until then. */
    private fun assertAsks(
        vm: CardDavSyncScopeViewModel,
        server: FakeCardDavScopeServer,
        removed: Int,
        sentBefore: Int = 0
    ) {
        assertEquals(removed, vm.state.removalCount)
        assertEquals("sent without a confirmation", sentBefore, server.saves.size)
        assertNull(vm.state.messageRes)
        assertNull(vm.state.saveError)
    }

    // --- Loading ---------------------------------------------------------------------------------

    @Test
    fun `opening shows the saved scope, its counts and every circle, and only reads`() = test {
        val saved = include(family, work, default = work)
        val server = FakeCardDavScopeServer(saved)
        val vm = opened(server)

        assertShows(vm, saved)
        assertCounts(vm, 17)
        assertEquals(listOf(family, friends, work), vm.state.circles)
        assertEquals(emptyList<Int>(), vm.state.warningRes)
        assertFalse(vm.state.isLoading)
        assertFalse(vm.state.isSaving)
        assertNull(vm.state.loadError)
        assertNull(vm.state.saveError)
        assertNull(vm.state.messageRes)
        assertNull(vm.state.removalCount)
        assertEquals(emptyList<CardDavSyncScopeInput>(), server.previews + server.saves)
    }

    @Test
    fun `it is loading until both the scope and the circles are there`() = test {
        val scopeGate = CompletableDeferred<Unit>()
        val circlesGate = CompletableDeferred<Unit>()
        val lateScope = FakeCardDavScopeServer(exclude(family)).apply { this.scopeGate = scopeGate }
        val lateCircles = FakeCardDavScopeServer(exclude(family))
            .apply { this.circlesGate = circlesGate }

        listOf(lateScope to scopeGate, lateCircles to circlesGate).forEach { (server, gate) ->
            val vm = opened(server)
            assertTrue(vm.state.isLoading)
            assertCannotSave(vm, server)

            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.state.isLoading)
            assertShows(vm, exclude(family))
            assertEquals(3, vm.state.circles.size)
        }
    }

    /** Without the saved scope, "All contacts" would be a guess; without the circles, no choice. */
    private fun TestScope.assertFailedLoad(
        error: ApiError,
        fail: FakeCardDavScopeServer.(ApiError?) -> Unit
    ) {
        val server = FakeCardDavScopeServer(include(family, default = family)).apply { fail(error) }
        val vm = opened(server)

        assertSame(error, vm.state.loadError)
        assertFalse(vm.state.isLoading)
        vm.setMode("all")
        assertCannotSave(vm, server)

        server.fail(null)
        vm.load()
        advanceUntilIdle()

        assertNull(vm.state.loadError)
        assertShows(vm, include(family, default = family))
        assertCounts(vm, 12)
        assertEquals(3, vm.state.circles.size)
    }

    @Test
    fun `a scope that does not load is an error with nothing to save, until a retry works`() =
        test {
            assertFailedLoad(serverError()) { scopeError = it }
            assertFailedLoad(noConnection()) { scopeError = it }
        }

    @Test
    fun `circles that do not load are an error with nothing to save, until a retry works`() = test {
        assertFailedLoad(serverError()) { circlesError = it }
        assertFailedLoad(noConnection()) { circlesError = it }
    }

    @Test
    fun `all 150 circles can be selected`() = test {
        val circles = manyCircles(150)
        val server = FakeCardDavScopeServer(circles = circles)
        val vm = opened(server)
        assertEquals(circles, vm.state.circles)

        vm.setMode("exclude")
        circles.forEach { vm.toggle(it) }
        save(vm)

        assertSent(server, CardDavSyncScopeInput("exclude", circles.map { it.id }.sorted(), null))
        assertNull(vm.state.saveError)
    }

    @Test
    fun `without any circles only all contacts can be chosen`() = test {
        val server = FakeCardDavScopeServer(circles = emptyList())
        val vm = opened(server)
        assertNull(vm.state.loadError)

        listOf("include", "exclude", "all").forEach { mode ->
            vm.setMode(mode)
            assertEquals(mode, vm.state.mode)
            assertCannotSave(vm, server)
        }
    }

    // --- Saving a selection ----------------------------------------------------------------------

    @Test
    fun `TC2 an include scope is sent with both circles and the chosen default`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)

        vm.setMode("include")
        vm.toggle(work, family)
        vm.setDefaultCircle(family.id)
        assertTrue(vm.state.canSave)
        save(vm)
        confirm(vm)

        val expected = include(family, work, default = family)
        assertSent(server, expected)
        assertShows(vm, expected)
        assertCounts(vm, 17)
        assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)
        assertNull(vm.state.saveError)
        assertNull(vm.state.removalCount)
        assertFalse(vm.state.isSaving)

        assertShows(opened(server), expected)
    }

    @Test
    fun `an exclude scope is sent with its default circle, or with none`() = test {
        listOf(null, friends).forEach { default ->
            val server = FakeCardDavScopeServer()
            val vm = opened(server)

            vm.setMode("exclude")
            vm.toggle(work)
            assertNull("exclude never picks a default itself", vm.state.defaultCircleId)
            vm.setDefaultCircle(default?.id)
            save(vm)
            assertAsks(vm, server, removed = 5)
            confirm(vm)

            assertSent(server, exclude(work, default = default))
            assertShows(opened(server), exclude(work, default = default))
        }
    }

    @Test
    fun `going back to all contacts sends no circles and no default`() = test {
        listOf(
            include(family, work, default = work),
            exclude(family, default = friends)
        ).forEach { saved ->
            val server = FakeCardDavScopeServer(saved)
            val vm = opened(server)

            vm.setMode("all")
            assertShows(vm, ALL)
            assertTrue(vm.state.canSave)
            save(vm)

            assertSent(server, ALL)
            assertNull(vm.state.saveError)
            assertShows(opened(server), ALL)
        }
    }

    @Test
    fun `all contacts clears the circles and the default, so include starts empty again`() = test {
        val server = FakeCardDavScopeServer(include(family, work, default = family))
        val vm = opened(server)

        vm.setMode("all")
        vm.setMode("include")

        assertShows(vm, include(default = null))
        assertCannotSave(vm, server)
    }

    @Test
    fun `what the server stored is shown, not what was sent`() = test {
        val server = FakeCardDavScopeServer().apply { storedInstead = exclude(work) }
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(friends)

        save(vm)
        confirm(vm)

        assertSent(server, exclude(friends))
        assertShows(vm, exclude(work))
        assertCounts(vm, 75)
        assertCannotSave(vm, server)
    }

    // --- The default circle ----------------------------------------------------------------------

    @Test
    fun `the first included circle becomes the default, and a second one does not replace it`() =
        test {
            val vm = opened(FakeCardDavScopeServer())
            vm.setMode("include")
            assertNull(vm.state.defaultCircleId)

            vm.toggle(work)
            assertShows(vm, include(work, default = work))
            vm.toggle(family)
            assertShows(vm, include(family, work, default = work))
        }

    @Test
    fun `TC5 unticking the default makes the remaining circle the default`() = test {
        val server = FakeCardDavScopeServer(include(family, work, default = family))
        val vm = opened(server)

        vm.toggle(family)

        assertShows(vm, include(work, default = work))
        save(vm)
        confirm(vm)
        assertSent(server, include(work, default = work))
    }

    @Test
    fun `TC5 of several remaining circles the first in the list becomes the default`() = test {
        val vm = opened(FakeCardDavScopeServer())
        vm.setMode("include")

        // Friends was ticked before Family; Family comes first in the list, as on web.
        vm.toggle(work, friends, family)
        assertEquals(work.id, vm.state.defaultCircleId)
        vm.toggle(work)

        assertShows(vm, include(family, friends, default = family))
    }

    @Test
    fun `unticking another included circle keeps the default`() = test {
        val vm = opened(FakeCardDavScopeServer(include(family, work, default = work)))

        vm.toggle(family)

        assertShows(vm, include(work, default = work))
    }

    @Test
    fun `unticking the last included circle leaves no default and nothing to save`() = test {
        val server = FakeCardDavScopeServer(include(family, default = family))
        val vm = opened(server)

        vm.toggle(family)

        assertShows(vm, include(default = null))
        assertCannotSave(vm, server)
    }

    @Test
    fun `TC6 excluding the default circle clears the default`() = test {
        val server = FakeCardDavScopeServer(exclude(work, default = family))
        val vm = opened(server)

        vm.toggle(friends)
        assertShows(vm, exclude(friends, work, default = family))
        vm.toggle(family)

        assertShows(vm, exclude(family, friends, work, default = null))
        save(vm)
        confirm(vm)
        assertSent(server, exclude(family, friends, work, default = null))
    }

    @Test
    fun `switching to exclude keeps the ticks and clears a default that is now excluded`() = test {
        val server = FakeCardDavScopeServer(include(family, work, default = family))
        val vm = opened(server)

        vm.setMode("exclude")

        assertShows(vm, exclude(family, work, default = null))
        assertTrue(vm.state.canSave)
        save(vm)
        // Everyone in Family and Work leaves, although 63 others are added.
        assertAsks(vm, server, removed = 17)
        confirm(vm)
        assertSent(server, exclude(family, work, default = null))
        assertNull(vm.state.saveError)
    }

    @Test
    fun `TC4 switching to include clears a default outside it, and Save waits for a new one`() =
        test {
            val server = FakeCardDavScopeServer(exclude(family, work, default = friends))
            val vm = opened(server)

            vm.setMode("include")
            assertShows(vm, include(family, work, default = null))
            assertCannotSave(vm, server)

            vm.setDefaultCircle(work.id)
            assertTrue(vm.state.canSave)
            save(vm)
            confirm(vm)
            assertSent(server, include(family, work, default = work))
        }

    @Test
    fun `changing only the default is a change, and removes nobody`() = test {
        val server = FakeCardDavScopeServer(include(family, work, default = family))
        val vm = opened(server)

        vm.setDefaultCircle(work.id)
        assertTrue(vm.state.canSave)
        save(vm)

        assertSent(server, include(family, work, default = work))
    }

    @Test
    fun `the default of an exclude scope can be removed`() = test {
        val server = FakeCardDavScopeServer(exclude(work, default = family))
        val vm = opened(server)

        vm.setDefaultCircle(null)
        save(vm)

        assertSent(server, exclude(work, default = null))
    }

    // --- Nothing to save -------------------------------------------------------------------------

    @Test
    fun `TC7 include and exclude without a circle cannot be saved`() = test {
        listOf("include", "exclude").forEach { mode ->
            val server = FakeCardDavScopeServer()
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
    fun `TC7 unticking the last circle of a saved exclude scope cannot be saved`() = test {
        val server = FakeCardDavScopeServer(exclude(work, default = family))
        val vm = opened(server)

        vm.toggle(work)

        assertShows(vm, exclude(default = family))
        assertCannotSave(vm, server)
    }

    @Test
    fun `a loaded scope without a change, or with one that was undone, cannot be saved`() = test {
        listOf(
            ALL,
            include(family, work, default = family),
            exclude(work, default = family)
        ).forEach { saved ->
            val server = FakeCardDavScopeServer(saved)
            val vm = opened(server)
            assertCannotSave(vm, server)

            if (saved != ALL) {
                vm.toggle(friends)
                assertTrue(vm.state.canSave)
                vm.toggle(friends)
            } else {
                vm.setMode("include")
                vm.toggle(family)
                assertTrue(vm.state.canSave)
                vm.setMode("all")
            }
            assertShows(vm, saved)
            assertCannotSave(vm, server)
        }
    }

    // --- The live preview ------------------------------------------------------------------------

    @Test
    fun `TC3 several quick changes send one preview, of the last selection`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)

        vm.setMode("include")
        vm.toggle(work, friends, family)
        vm.toggle(friends, work)
        runCurrent()
        assertEquals("sent without a pause", emptyList<Any>(), server.previews)

        advanceUntilIdle()

        assertEquals(listOf(include(family, default = family)), server.previews)
        assertCounts(vm, 12)
        assertEquals("a preview saves nothing", emptyList<Any>(), server.saves)
    }

    @Test
    fun `TC3 every change starts the pause again`() = test {
        val server = FakeCardDavScopeServer(include(family, default = family))
        val vm = opened(server)

        repeat(9) {
            vm.toggle(work)
            advanceTimeBy(TAP_INTERVAL_MS)
            assertEquals("tap ${it + 1}", emptyList<Any>(), server.previews)
        }
        advanceUntilIdle()

        assertEquals(
            listOf(include(family, work, default = family)),
            server.previews.map { it.copy(circleIds = it.circleIds.sorted()) }
        )
        assertCounts(vm, 17)
    }

    @Test
    fun `a later change is previewed again`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(family)
        advanceUntilIdle()
        assertCounts(vm, 68)

        vm.toggle(work)
        advanceUntilIdle()

        assertCounts(vm, 63)
    }

    @Test
    fun `a late preview of an older selection does not replace the newer one`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeCardDavScopeServer(ALL).apply { previewGate = gate }
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(family)
        advanceUntilIdle()
        assertEquals(1, server.previews.size)

        server.previewGate = null
        vm.toggle(work)
        advanceUntilIdle()
        assertCounts(vm, 63)
        gate.complete(Unit)
        advanceUntilIdle()

        assertCounts(vm, 63)
    }

    @Test
    fun `a late preview does not replace the counts of the saved scope after an undo`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeCardDavScopeServer(exclude(work)).apply { previewGate = gate }
        val vm = opened(server)
        vm.toggle(family)
        advanceUntilIdle()

        vm.toggle(family)
        server.previewGate = null
        gate.complete(Unit)
        advanceUntilIdle()

        assertCounts(vm, 75)
    }

    @Test
    fun `a failed preview is no error, and does not leave the counts of an older selection`() =
        test {
            val server = FakeCardDavScopeServer()
            val vm = opened(server)
            vm.setMode("include")
            vm.toggle(family)
            advanceUntilIdle()
            assertCounts(vm, 12)

            server.previewError = noConnection()
            vm.toggle(work)
            advanceUntilIdle()

            assertNotEquals("12 is the count without Work", 12, vm.state.inScopeCount)
            assertNull(vm.state.loadError)
            assertNull(vm.state.saveError)
            assertShows(vm, include(family, work, default = family))
            assertTrue(vm.state.canSave)

            server.previewError = null
            vm.toggle(friends)
            advanceUntilIdle()
            assertCounts(vm, 18)
        }

    // --- Fewer contacts: the confirmation --------------------------------------------------------

    @Test
    fun `TC8 fewer contacts are asked about first, and confirming sends the scope once`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)

        save(vm)
        assertAsks(vm, server, removed = 68)
        confirm(vm)

        assertSent(server, include(family, default = family))
        assertNull("the dialog is closed", vm.state.removalCount)
        assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)
        assertFalse(vm.state.isSaving)
        assertCounts(vm, 12)
        assertCannotSave(vm, server)
    }

    @Test
    fun `TC8 cancelling sends nothing, keeps the selection, and the next Save asks again`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        save(vm)
        assertAsks(vm, server, removed = 68)

        vm.cancelSave()
        advanceUntilIdle()

        assertNull(vm.state.removalCount)
        assertSent(server)
        assertEquals("nothing changed on the server", ALL, server.scope)
        assertNull(vm.state.messageRes)
        assertNull("changing one's mind is no error", vm.state.saveError)
        assertFalse(vm.state.isSaving)
        assertShows(vm, include(family, default = family))
        assertTrue(vm.state.canSave)

        save(vm)
        assertAsks(vm, server, removed = 68)
    }

    @Test
    fun `swapping a circle for one of the same size asks about everyone in the old circle`() =
        test {
            val server = FakeCardDavScopeServer(include(family, default = family))
                .apply { members[friends.id] = 12 }
            val vm = opened(server)
            vm.toggle(friends, family)

            save(vm)
            assertAsks(vm, server, removed = 12)
            assertCounts(vm, 12)
            confirm(vm)

            assertSent(server, include(friends, default = friends))
            assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)
        }

    @Test
    fun `contacts that are added do not lower the number that is asked about`() = test {
        // Family (12) leaves; Friends (1) and Work (5) are added.
        val narrower = FakeCardDavScopeServer(include(family, default = family))
        val vm = opened(narrower)
        vm.toggle(friends, work, family)
        save(vm)
        assertAsks(vm, narrower, removed = 12)
        confirm(vm)
        assertSent(narrower, include(friends, work, default = friends))

        // Work (5) leaves; the other 75 are added.
        val wider = FakeCardDavScopeServer(include(work, default = work))
        val other = opened(wider)
        other.setMode("exclude")
        save(other)
        assertAsks(other, wider, removed = 5)
        confirm(other)
        assertSent(wider, exclude(work))
    }

    @Test
    fun `confirming a swap asks again when the stored scope has grown meanwhile`() = test {
        val server = FakeCardDavScopeServer(include(family, default = family))
            .apply { members[friends.id] = 12 }
        val vm = opened(server)
        vm.toggle(friends, family)
        save(vm)
        assertAsks(vm, server, removed = 12)

        server.scope = include(family, work, default = family)
        confirm(vm)

        assertAsks(vm, server, removed = 17)
        confirm(vm)
        assertSent(server, include(friends, default = friends))
    }

    @Test
    fun `adding a circle removes nobody and is saved without a dialog`() = test {
        val server = FakeCardDavScopeServer(include(family, default = family))
        val vm = opened(server)
        vm.toggle(work)

        save(vm)

        assertNull(vm.state.removalCount)
        assertSent(server, include(family, work, default = family))
    }

    @Test
    fun `Save does not read the scope again when the preview says how many are removed`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        server.scopeError = serverError()

        save(vm)

        assertNull("the scope was read again", vm.state.saveError)
        assertAsks(vm, server, removed = 68)
        confirm(vm)
        assertSent(server, include(family, default = family))
    }

    @Test
    fun `an older server without a removed count is asked by the difference of the counts`() =
        test {
            val server = FakeCardDavScopeServer(include(family, default = family))
                .apply { reportsRemovedCount = false }
            val vm = opened(server)
            vm.toggle(work, family)

            save(vm)
            assertAsks(vm, server, removed = 7)

            // The scope is read again, so the difference is with what is stored now.
            server.scope = ALL
            confirm(vm)
            assertAsks(vm, server, removed = 75)
            confirm(vm)
            assertSent(server, include(work, default = work))
        }

    @Test
    fun `one fewer contact is already asked about`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(friends)

        save(vm)

        assertAsks(vm, server, removed = 1)
    }

    @Test
    fun `a scope that leaves no contact at all is asked about with all of them`() = test {
        val server = FakeCardDavScopeServer().apply { members[work.id] = 0 }
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(work)

        save(vm)

        assertAsks(vm, server, removed = 80)
    }

    @Test
    fun `the same number of contacts is saved without a dialog`() = test {
        val server = FakeCardDavScopeServer().apply { members[work.id] = 0 }
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(work)

        save(vm)

        assertNull(vm.state.removalCount)
        assertSent(server, exclude(work))
        assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)
    }

    @Test
    fun `TC9 more contacts are saved without a dialog`() = test {
        val server = FakeCardDavScopeServer(include(family, default = family))
        val vm = opened(server)
        vm.setMode("all")

        save(vm)

        assertNull(vm.state.removalCount)
        assertSent(server, ALL)
        assertCounts(vm, 80)
        assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)
    }

    @Test
    fun `Save asks the server again, so a contact added to the circle since then counts`() = test {
        val server = FakeCardDavScopeServer().apply { members[work.id] = 0 }
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(work)
        advanceUntilIdle()
        assertCounts(vm, 80)

        server.members[work.id] = 2
        server.previews.clear()
        save(vm)

        assertEquals(listOf(exclude(work)), server.previews)
        assertAsks(vm, server, removed = 2)
    }

    @Test
    fun `Save asks the server again, so an outdated live preview does not raise a dialog`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("exclude")
        vm.toggle(work)
        advanceUntilIdle()
        assertCounts(vm, 75)

        server.members[work.id] = 0
        save(vm)

        assertNull(vm.state.removalCount)
        assertSent(server, exclude(work))
    }

    @Test
    fun `saving before the live preview has been sent still asks, and saves once`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)

        vm.save()
        runCurrent()
        assertAsks(vm, server, removed = 68)
        vm.confirmSave()
        advanceUntilIdle()

        assertSent(server, include(family, default = family))
        assertCounts(vm, 12)
        assertNull(vm.state.removalCount)
    }

    @Test
    fun `nothing is sent when the preview on Save fails`() = test {
        val refused = ApiError.Client(400, FakeCardDavScopeServer.RAW_SERVER_TEXT)
        listOf(serverError(), noConnection(), refused).forEach { error ->
            val server = FakeCardDavScopeServer()
            val vm = opened(server)
            vm.setMode("include")
            vm.toggle(family)
            advanceUntilIdle()

            server.previewError = error
            save(vm)

            assertSent(server)
            assertSame(error, vm.state.saveError)
            assertNull(vm.state.removalCount)
            assertNull(vm.state.messageRes)
            assertFalse(vm.state.isSaving)
            assertShows(vm, include(family, default = family))
            assertTrue(vm.state.canSave)

            // There is no dialog to confirm.
            confirm(vm)
            assertSent(server)

            server.previewError = null
            save(vm)
            assertAsks(vm, server, removed = 68)
        }
    }

    @Test
    fun `the next Save compares with the scope that was saved last`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        save(vm)
        confirm(vm)

        vm.toggle(work)
        save(vm)
        assertNull("17 instead of 12", vm.state.removalCount)
        assertEquals(2, server.saves.size)

        vm.toggle(family)
        save(vm)
        assertAsks(vm, server, removed = 12, sentBefore = 2)
    }

    @Test
    fun `narrowing a scope changed on another device since it was opened compares with the fresh scope`() =
        test {
            // Opened at 80/80, then another device widened it to Family + Work (17) before Save.
            // Saving only Family is 12: 5 fewer than the fresh 17 (not 68 fewer than the stale 80).
            val server = FakeCardDavScopeServer()
            val vm = opened(server)
            server.scope = include(family, work, default = family)
            vm.setMode("include")
            vm.toggle(family)

            save(vm)

            assertAsks(vm, server, removed = 5)
            assertSent(server)
        }

    @Test
    fun `Save sends nothing when re-reading the current scope fails on an older server`() = test {
        val error = serverError()
        val server = FakeCardDavScopeServer().apply { reportsRemovedCount = false }
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        advanceUntilIdle()
        server.scopeError = error

        save(vm)

        assertSame(error, vm.state.saveError)
        assertSent(server)
        assertNull("no confirmation without the fresh count", vm.state.removalCount)
        assertNull(vm.state.messageRes)
        assertFalse(vm.state.isSaving)
        assertShows(vm, include(family, default = family))
        assertTrue(vm.state.canSave)

        server.scopeError = null
        save(vm)
        assertAsks(vm, server, removed = 68)
        confirm(vm)
        assertSent(server, include(family, default = family))
    }

    @Test
    fun `what is sent is the scope that was asked about, even if a circle is tapped meanwhile`() =
        test {
            val gate = CompletableDeferred<Unit>()
            val server = FakeCardDavScopeServer()
            val vm = opened(server)
            vm.setMode("include")
            vm.toggle(family)
            advanceUntilIdle()
            assertCounts(vm, 12)
            server.previewGate = gate

            vm.save()
            runCurrent()
            vm.toggle(work)
            gate.complete(Unit)
            advanceUntilIdle()

            // Ignoring the tap, or dropping the save, would both do; an unasked scope would not.
            assertSent(server)
            vm.state.removalCount?.let { removed ->
                confirm(vm)
                assertEquals(80 - removed, server.inScope(server.saves.single()))
            }
        }

    @Test
    fun `a second tap on Save asks and sends once`() = test {
        val previewGate = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        advanceUntilIdle()
        server.previews.clear()
        server.previewGate = previewGate
        server.saveGate = saveGate

        // Two taps before anything has run, then one while the preview waits for its answer.
        vm.save()
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.isSaving)
        assertCannotSave(vm, server)
        assertEquals("previews", 1, server.previews.size)
        previewGate.complete(Unit)
        advanceUntilIdle()
        assertAsks(vm, server, removed = 68)

        vm.confirmSave()
        vm.confirmSave()
        advanceUntilIdle()
        assertTrue(vm.state.isSaving)
        assertNull(vm.state.removalCount)
        assertCannotSave(vm, server)
        saveGate.complete(Unit)
        advanceUntilIdle()

        assertSent(server, include(family, default = family))
        assertFalse(vm.state.isSaving)
    }

    @Test
    fun `Save does not get past the open dialog`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        save(vm)

        save(vm)

        assertAsks(vm, server, removed = 68)
    }

    @Test
    fun `a confirmation without a dialog sends nothing`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        confirm(vm)
        vm.setMode("include")
        vm.toggle(family)
        confirm(vm)

        save(vm)
        assertAsks(vm, server, removed = 68)
        vm.cancelSave()
        confirm(vm)

        assertSent(server)
    }

    // --- Warnings --------------------------------------------------------------------------------

    @Test
    fun `the warning of a saved scope that lost its circles or default is shown`() = test {
        mapOf(
            include(default = null) to R.string.settings_carddav_scope_warnings_scope_empty,
            include(family, default = null) to
                R.string.settings_carddav_scope_warnings_default_circle_missing,
            exclude() to R.string.settings_carddav_scope_warnings_exclusion_empty
        ).forEach { (saved, text) ->
            val server = FakeCardDavScopeServer(saved)
            val vm = opened(server)
            assertEquals(listOf(text), vm.state.warningRes)
            assertCannotSave(vm, server)
        }
    }

    @Test
    fun `TC10 the preview's warning is shown as this app's own text`() = test {
        val server = FakeCardDavScopeServer()
            .apply { previewWarnings = listOf(warning("default_circle_missing")) }
        val vm = opened(server)
        assertEquals(emptyList<Int>(), vm.state.warningRes)

        vm.setMode("include")
        vm.toggle(family)
        advanceUntilIdle()

        assertEquals(
            listOf(R.string.settings_carddav_scope_warnings_default_circle_missing),
            vm.state.warningRes
        )
    }

    @Test
    fun `a warning goes away with the change that fixes it, and stays away after saving`() = test {
        val server = FakeCardDavScopeServer(include(family, default = null))
        val vm = opened(server)
        assertEquals(1, vm.state.warningRes.size)

        vm.setDefaultCircle(family.id)
        advanceUntilIdle()
        assertEquals(emptyList<Int>(), vm.state.warningRes)
        save(vm)

        assertSent(server, include(family, default = family))
        assertEquals(emptyList<Int>(), vm.state.warningRes)
    }

    @Test
    fun `a warning from a newer server does not hide the ones this app knows`() = test {
        val warnings = listOf(warning("from_the_future"), warning("exclusion_empty"))
        val vm = opened(FakeCardDavScopeServer().apply { scopeWarnings = warnings })

        assertNull(vm.state.loadError)
        assertTrue(
            R.string.settings_carddav_scope_warnings_exclusion_empty in vm.state.warningRes
        )
    }

    // --- A failed save ---------------------------------------------------------------------------

    @Test
    fun `TC11 a failed save shows the error, keeps the selection, and asks again`() = test {
        listOf(serverError(), noConnection()).forEach { error ->
            val server = FakeCardDavScopeServer().apply { saveError = error }
            val vm = opened(server)
            vm.setMode("include")
            vm.toggle(work, family)

            save(vm)
            confirm(vm)

            assertEquals(1, server.saves.size)
            assertSame(error, vm.state.saveError)
            assertNull(vm.state.removalCount)
            assertNull(vm.state.messageRes)
            assertFalse(vm.state.isSaving)
            assertShows(vm, include(family, work, default = work))
            assertTrue("it is still unsaved", vm.state.canSave)

            server.saveError = null
            save(vm)
            assertAsks(vm, server, removed = 63, sentBefore = 1)
            confirm(vm)

            assertEquals(include(family, work, default = work), server.scope)
            assertNull(vm.state.saveError)
            assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)
        }
    }

    @Test
    fun `TC11 a failed save that needed no dialog keeps the selection too`() = test {
        val error = serverError()
        val server = FakeCardDavScopeServer(exclude(work)).apply { saveError = error }
        val vm = opened(server)
        vm.setMode("all")

        save(vm)

        assertSame(error, vm.state.saveError)
        assertShows(vm, ALL)
        assertTrue(vm.state.canSave)
    }

    @Test
    fun `a failed or cancelled save does not leave the success text of an earlier one`() = test {
        listOf<CardDavSyncScopeViewModel.() -> Unit>({ confirmSave() }, { cancelSave() }).forEach {
            val server = FakeCardDavScopeServer(include(family, default = family))
            val vm = opened(server)
            vm.toggle(friends)
            save(vm)
            assertEquals(R.string.settings_carddav_scope_save_success, vm.state.messageRes)

            server.saveError = serverError()
            vm.toggle(family)
            save(vm)
            vm.it()
            advanceUntilIdle()

            assertNull(vm.state.messageRes)
        }
    }

    @Test
    fun `an unanswered save leaves every valid choice saveable, the earlier one too`() = test {
        listOf(serverError(), noConnection()).forEach { error ->
            val before = include(family, default = family)
            val wider = include(family, friends, default = family)
            val server = FakeCardDavScopeServer(before).apply { saveError = error }
            val vm = opened(server)
            vm.toggle(friends)
            save(vm)
            assertSame(error, vm.state.saveError)

            // The server stored it, only the answer was lost: the earlier choice must be sendable.
            server.scope = wider
            server.saveError = null
            vm.toggle(friends)
            advanceUntilIdle()

            assertShows(vm, before)
            assertCounts(vm, 12)
            assertTrue(vm.state.canSave)
            save(vm)
            assertAsks(vm, server, removed = 1, sentBefore = 1)
            confirm(vm)
            assertEquals(before, server.scope)
        }
    }

    @Test
    fun `a refused save stored nothing, so the earlier choice is not a change`() = test {
        val server = FakeCardDavScopeServer(include(family, default = family))
        val vm = opened(server)
        vm.toggle(friends)
        server.saveError = ApiError.Client(400, "refused")
        save(vm)

        vm.toggle(friends)
        advanceUntilIdle()

        assertCannotSave(vm, server)
        assertCounts(vm, 12)
    }

    @Test
    fun `confirming asks again when more contacts would now be removed than were confirmed`() =
        test {
            val server = FakeCardDavScopeServer(include(family, work, default = family))
            val vm = opened(server)
            vm.toggle(work)
            save(vm)
            assertAsks(vm, server, removed = 5)

            // Another device widens the scope while the dialog is open.
            server.scope = ALL
            confirm(vm)

            assertAsks(vm, server, removed = 68)
            confirm(vm)
            assertSent(server, include(family, default = family))
        }

    @Test
    fun `confirming sends nothing when the count can no longer be checked`() = test {
        listOf<FakeCardDavScopeServer.() -> Unit>(
            // Only an older server's count needs the scope again.
            {
                reportsRemovedCount = false
                scopeError = serverError()
            },
            { previewError = serverError() }
        ).forEach { breakServer ->
            val server = FakeCardDavScopeServer()
            val vm = opened(server)
            vm.setMode("include")
            vm.toggle(family)
            save(vm)

            server.breakServer()
            confirm(vm)

            assertSent(server)
            assertTrue(vm.state.saveError != null)
            assertNull(vm.state.removalCount)
            assertTrue(vm.state.canSave)
        }
    }

    @Test
    fun `cancelling a Save tapped before the live preview still shows the count`() = test {
        val server = FakeCardDavScopeServer()
        val vm = opened(server)
        vm.setMode("include")
        vm.toggle(family)
        save(vm)

        vm.cancelSave()

        assertTrue(vm.state.hasCounts)
        assertCounts(vm, 12)
    }

    // --- Saved scopes the screen cannot fully show -----------------------------------------------

    private val deletedCircle = Circle(id = "c0-deleted", name = "Deleted")

    @Test
    fun `a saved circle and default that no longer exist are not sent with the next change`() =
        test {
            // The server refuses an unknown circle, and the user has no row to untick it with.
            val server = FakeCardDavScopeServer(
                include(deletedCircle, family, default = deletedCircle)
            )
            val vm = opened(server)
            assertNull(vm.state.loadError)
            assertCannotSave(vm, server)

            vm.toggle(friends)
            save(vm)

            assertSent(server, include(family, friends, default = family))
            assertNull(vm.state.saveError)
        }

    @Test
    fun `a saved circle that no longer exists does not count as a selected one`() = test {
        val server = FakeCardDavScopeServer(include(deletedCircle, family, default = family))
        val vm = opened(server)

        vm.toggle(family)

        assertEquals("include", vm.state.mode)
        assertNull(vm.state.defaultCircleId)
        assertCannotSave(vm, server)
    }

    @Test
    fun `a mode from a newer server is not overwritten by opening the screen`() = test {
        val server = FakeCardDavScopeServer(CardDavSyncScopeInput("favorites", emptyList(), null))
        val vm = opened(server)

        assertNull(vm.state.loadError)
        assertCannotSave(vm, server)

        vm.setMode("all")
        assertTrue("replacing it is a change", vm.state.canSave)
        save(vm)
        assertSent(server, ALL)
    }

    private companion object {
        /** A quick tap: shorter than the web's pause of 250 ms. */
        const val TAP_INTERVAL_MS = 100L
    }
}
