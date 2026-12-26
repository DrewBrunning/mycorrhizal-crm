package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.FAMILY_URL
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.NEW_PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.STORED_PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.SYNCED_AT
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.family
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.loginRefused
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.timeout
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.work
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Issue #3901: the Contact sync section of the Calendar sync screen. TC numbers are the ticket's.
 * Decision: adding an address book starts its first sync at once, as web and the calendar form do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactSyncViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    private fun TestScope.opened(server: FakeContactSyncServer): CalendarSyncViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private val CalendarSyncViewModel.state get() = uiState.value

    private val CalendarSyncViewModel.books get() = state.contactSubscriptions

    private fun CalendarSyncViewModel.book(id: Int) = books.single { it.id == id }

    /** The form as it opens for [book]: everything filled in but the password. */
    private fun formOf(book: ContactSubscription) = ContactSubscriptionForm(
        name = book.name,
        url = book.url,
        username = book.username,
        password = "",
        clearPassword = false,
        syncEnabled = book.syncEnabled
    )

    private fun TestScope.add(vm: CalendarSyncViewModel, form: ContactSubscriptionForm) {
        vm.openContactEditor(null)
        vm.saveContact(form)
        advanceUntilIdle()
    }

    /** Opens the form of address book [id], changes it, and saves. */
    private fun TestScope.edit(
        vm: CalendarSyncViewModel,
        id: Int = 1,
        change: ContactSubscriptionForm.() -> ContactSubscriptionForm
    ) {
        val book = vm.book(id)
        vm.openContactEditor(book)
        vm.saveContact(formOf(book).change())
        advanceUntilIdle()
    }

    private val newBook =
        ContactSubscriptionForm(name = "Friends", url = "https://dav.example.com/friends/")

    // --- Adding ----------------------------------------------------------------------------------

    @Test
    fun `TC2 an added address book appears in the section and the form closes`() = test {
        val server = FakeContactSyncServer(books = emptyList())
        val vm = opened(server)

        vm.openContactEditor(null)
        assertNotNull("the form is not open", vm.state.contactEditor)
        assertNull(vm.state.contactEditor?.subscription)
        vm.saveContact(newBook)
        advanceUntilIdle()

        assertEquals(1, server.creates.size)
        assertEquals(emptyList<Any>(), server.updates)
        assertEquals(listOf("Friends"), vm.books.map { it.name })
        assertEquals("not what the server has", server.books, vm.books)
        assertEquals("the first sync did not start at once", listOf(1), server.syncs)
        assertEquals(server.counts, vm.state.lastContactSyncResult)
        assertNull(vm.state.contactEditor)
        assertNull(vm.state.error)
    }

    @Test
    fun `adding keeps the address books that are there`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)

        add(vm, newBook)

        assertEquals(listOf("Family", "Work", "Friends"), vm.books.map { it.name })
        assertEquals("only the new one syncs first", listOf(3), server.syncs)
    }

    @Test
    fun `everything typed is sent, trimmed except for the password`() = test {
        val server = FakeContactSyncServer(books = emptyList())
        val vm = opened(server)

        add(
            vm,
            ContactSubscriptionForm(
                name = "  My friends ",
                url = " https://dav.example.com/friends/  ",
                username = " drew ",
                password = " fake pass ",
                clearPassword = false,
                syncEnabled = false
            )
        )

        val sent = server.creates.single()
        assertEquals("My friends", sent.name)
        assertEquals("https://dav.example.com/friends/", sent.url)
        assertEquals("drew", sent.username)
        assertEquals(" fake pass ", sent.password)
        assertEquals(false, sent.syncEnabled)
        assertNotEquals("a new one has nothing to clear", true, sent.clearPassword)
    }

    @Test
    fun `without a user name and a password none are stored, and it syncs automatically`() = test {
        val server = FakeContactSyncServer(books = emptyList())
        val vm = opened(server)

        add(vm, newBook)

        val sent = server.creates.single()
        assertTrue(sent.username.isNullOrEmpty())
        assertNull("no password was typed", sent.password)
        assertNotEquals(true, sent.clearPassword)
        assertTrue(server.books.single().syncEnabled)
        assertFalse(server.books.single().hasPassword)
        assertEquals(listOf(1), server.syncs)
    }

    // --- The stored password ---------------------------------------------------------------------

    private fun assertPasswordKept(server: FakeContactSyncServer, sent: ContactSubscriptionInput) {
        assertNull("a password that was not typed is sent", sent.password)
        assertNotEquals("the stored password is cleared", true, sent.clearPassword)
        assertEquals(STORED_PASSWORD, server.passwords[1])
    }

    @Test
    fun `TC4 editing only the name keeps the password and everything else`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)

        edit(vm) { copy(name = "Relatives") }

        val update = server.updates.single()
        assertEquals(1, update.id)
        assertPasswordKept(server, update.input)
        // The server empties a user name that is not sent.
        assertEquals(family().copy(name = "Relatives"), server.book(1))
        assertEquals(listOf(family().copy(name = "Relatives")), vm.books)
        assertEquals(emptyList<Any>(), server.creates)
        assertNull(vm.state.contactEditor)
    }

    @Test
    fun `TC5 Clear password removes the stored password`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)

        edit(vm) { copy(clearPassword = true) }

        val sent = server.updates.single().input
        assertEquals(true, sent.clearPassword)
        assertNull(sent.password)
        assertNull(server.passwords[1])
        assertFalse("still shown as set", vm.book(1).hasPassword)
        assertEquals("the rest changed", family().copy(hasPassword = false), server.book(1))
    }

    @Test
    fun `a typed password replaces the stored one`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)

        edit(vm) { copy(password = NEW_PASSWORD) }

        assertNotEquals(true, server.updates.single().input.clearPassword)
        assertEquals(NEW_PASSWORD, server.passwords[1])
        assertTrue(vm.book(1).hasPassword)
    }

    @Test
    fun `a new password and Clear password are never sent together`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)

        edit(vm) { copy(password = NEW_PASSWORD, clearPassword = true) }

        // The server would drop the new password without a word; clearing wins and the
        // password is never sent alongside it.
        val sent = server.updates.single().input
        assertFalse("both sent", !sent.password.isNullOrEmpty() && sent.clearPassword == true)
        assertEquals(true, sent.clearPassword)
        assertNull(sent.password)
        assertNull(server.passwords[1])
    }

    @Test
    fun `the password of one save is not sent with the next`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        edit(vm, id = 2) { copy(password = NEW_PASSWORD) }

        edit(vm, id = 1) { copy(name = "Relatives") }
        edit(vm, id = 2) { copy(name = "Office") }

        assertPasswordKept(server, server.updates[1].input)
        assertNull(server.updates[2].input.password)
        assertEquals(NEW_PASSWORD, server.passwords[2])
    }

    @Test
    fun `clearing the user name also clears the stored password`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)

        edit(vm) { copy(username = " ") }

        val sent = server.updates.single().input
        assertTrue(sent.username.isNullOrEmpty())
        assertEquals(
            "the stored password would be sent with an empty user name",
            true,
            sent.clearPassword
        )
        assertNull(sent.password)
        assertNull(server.passwords[1])
        assertFalse("still shown as set", vm.book(1).hasPassword)
        assertEquals("", vm.book(1).username)
    }

    @Test
    fun `turning automatic syncing on and off is sent`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)

        edit(vm, id = 1) { copy(syncEnabled = false) }
        edit(vm, id = 2) { copy(syncEnabled = true) }

        assertFalse(vm.book(1).syncEnabled)
        assertTrue(vm.book(2).syncEnabled)
    }

    // --- The form while saving and after a failure -----------------------------------------------

    @Test
    fun `opening and closing the form sends nothing`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)

        vm.openContactEditor(family())
        assertEquals(family(), vm.state.contactEditor?.subscription)
        vm.closeContactEditor()
        advanceUntilIdle()

        assertNull(vm.state.contactEditor)
        assertEquals(emptyList<Any>(), server.creates + server.updates)
    }

    @Test
    fun `a double tap on Save sends one request`() = test {
        listOf(null, family()).forEach { book ->
            val gate = CompletableDeferred<Unit>()
            val server = FakeContactSyncServer().apply { saveGate = gate }
            val vm = opened(server)
            vm.openContactEditor(book)

            // Two taps before anything has run, then one while the request waits for its answer.
            vm.saveContact(newBook)
            vm.saveContact(newBook)
            advanceUntilIdle()
            assertEquals(true, vm.state.contactEditor?.isSaving)
            vm.saveContact(newBook)
            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, server.creates.size + server.updates.size)
            assertNull(vm.state.contactEditor)
        }
    }

    @Test
    fun `a failed save keeps the form open with the error, and can be repeated`() = test {
        listOf(null, family()).forEach { book ->
            listOf(serverError(), noConnection(), timeout()).forEach { error ->
                val server = FakeContactSyncServer().apply {
                    createError = error
                    updateError = error
                }
                val vm = opened(server)
                vm.openContactEditor(book)
                vm.saveContact(newBook)
                advanceUntilIdle()

                val editor = vm.state.contactEditor
                assertSame(error, editor?.error)
                assertEquals(false, editor?.isSaving)
                assertEquals("another address book is being edited", book, editor?.subscription)
                assertEquals(listOf(family()), vm.books)

                server.createError = null
                server.updateError = null
                vm.saveContact(newBook)
                advanceUntilIdle()

                assertNull(vm.state.contactEditor)
                assertTrue("Friends" in vm.books.map { it.name })
            }
        }
    }

    @Test
    fun `Cancel and Back are ignored while saving, so a late refusal is shown`() = test {
        val gate = CompletableDeferred<Unit>()
        val refusal = serverError()
        val server = FakeContactSyncServer().apply {
            saveGate = gate
            updateError = refusal
        }
        val vm = opened(server)
        vm.openContactEditor(family())
        vm.saveContact(formOf(family()).copy(name = "Relatives"))
        advanceUntilIdle()
        assertEquals(true, vm.state.contactEditor?.isSaving)

        vm.closeContactEditor()
        assertNotNull("the form closed while the save was running", vm.state.contactEditor)

        gate.complete(Unit)
        advanceUntilIdle()
        val editor = vm.state.contactEditor
        assertNotNull("the refusal was hidden", editor)
        assertSame(refusal, editor?.error)
        assertEquals(false, editor?.isSaving)

        vm.closeContactEditor()
        assertNull(vm.state.contactEditor)
    }

    @Test
    fun `the error of one form is gone when the next one opens`() = test {
        val server = FakeContactSyncServer().apply { createError = serverError() }
        val vm = opened(server)
        add(vm, newBook)
        assertNotNull(vm.state.contactEditor?.error)

        vm.closeContactEditor()
        vm.openContactEditor(family())

        assertNull(vm.state.contactEditor?.error)
    }

    @Test
    fun `moving to another server asks for the password again, and then takes it`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        val moved = "https://other.example.com/dav/"

        edit(vm) { copy(url = moved) }

        val error = vm.state.contactEditor?.error as ApiError.Client
        assertEquals(ErrorReasonCode.INTEGRATION_PASSWORD_REENTRY_REQUIRED, error.reason?.code)
        assertEquals(FAMILY_URL, server.book(1).url)

        vm.saveContact(formOf(family()).copy(url = moved, password = NEW_PASSWORD))
        advanceUntilIdle()

        assertNull(vm.state.contactEditor)
        assertEquals(moved, vm.book(1).url)
        assertEquals(NEW_PASSWORD, server.passwords[1])
    }

    @Test
    fun `an edit of an address book deleted elsewhere fails in the form and creates nothing`() =
        test {
            val server = FakeContactSyncServer()
            val vm = opened(server)
            server.deleteElsewhere(1)

            edit(vm) { copy(name = "Relatives") }

            assertEquals(404, (vm.state.contactEditor?.error as ApiError.Client).code)
            assertEquals(1, server.updates.size)
            assertEquals(emptyList<Any>(), server.creates)
        }

    // --- Syncing ---------------------------------------------------------------------------------

    private fun TestScope.sync(vm: CalendarSyncViewModel, id: Int = 1) {
        vm.syncContact(vm.book(id))
        advanceUntilIdle()
    }

    @Test
    fun `TC6 Sync now shows the four counts and the new time`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        assertNull(vm.book(1).lastSyncedAt)

        sync(vm)

        assertEquals(listOf(1), server.syncs)
        assertEquals(
            ContactSyncResult(created = 3, updated = 2, archived = 1, skipped = 4),
            vm.state.lastContactSyncResult
        )
        assertEquals(SYNCED_AT, vm.book(1).lastSyncedAt)
        assertEquals("the other one changed", work(), vm.book(2))
        assertNull(vm.state.error)
        assertEquals(emptySet<Int>(), vm.state.syncingContactIds)
    }

    @Test
    fun `the counts stay when the list cannot be reloaded after a sync`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        server.listError = noConnection()

        sync(vm)

        assertEquals(server.counts, vm.state.lastContactSyncResult)
        assertEquals(listOf(1), vm.books.map { it.id })
        assertEquals(emptySet<Int>(), vm.state.syncingContactIds)
    }

    @Test
    fun `TC7 a failed sync shows the error, reloads the list and can be repeated`() = test {
        listOf(loginRefused(), serverError(), noConnection(), timeout()).forEach { error ->
            val server = FakeContactSyncServer().apply { syncError = error }
            val vm = opened(server)
            val lists = server.lists

            sync(vm)

            assertSame(error, vm.state.error)
            assertNull(vm.state.lastContactSyncResult)
            assertTrue("not reloaded", server.lists > lists)
            assertEquals("error", vm.book(1).lastSyncStatus)
            assertEquals(emptySet<Int>(), vm.state.syncingContactIds)
            assertEquals("repeated by itself", listOf(1), server.syncs)

            server.syncError = null
            sync(vm)

            assertNull("the old error stays", vm.state.error)
            assertEquals(server.counts, vm.state.lastContactSyncResult)

            server.syncError = error
            sync(vm)

            assertNull("the old counts stay", vm.state.lastContactSyncResult)
        }
    }

    @Test
    fun `TC8 a running sync is not started again, and other address books are free`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer(listOf(family(), work())).apply { syncGates[1] = gate }
        val vm = opened(server)

        vm.syncContact(vm.book(1))
        vm.syncContact(vm.book(1))
        advanceUntilIdle()
        assertEquals(setOf(1), vm.state.syncingContactIds)
        sync(vm, id = 1)
        assertEquals(listOf(1), server.syncs)

        sync(vm, id = 2)
        assertEquals(listOf(1, 2), server.syncs)
        assertEquals("the end of one ended both", setOf(1), vm.state.syncingContactIds)
        assertEquals(SYNCED_AT, vm.book(2).lastSyncedAt)
        assertNull(vm.book(1).lastSyncedAt)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(emptySet<Int>(), vm.state.syncingContactIds)
        assertEquals(SYNCED_AT, vm.book(1).lastSyncedAt)
        sync(vm, id = 1)
        assertEquals(listOf(1, 2, 1), server.syncs)
    }

    @Test
    fun `a calendar with the same id is not shown as syncing`() = test {
        val calendar = CalendarSubscription(id = 1, name = "Personal")
        val server = FakeContactSyncServer(calendars = listOf(calendar))
            .apply { syncGates[1] = CompletableDeferred() }
        val vm = opened(server)

        sync(vm)

        assertEquals(setOf(1), vm.state.syncingContactIds)
        assertEquals(emptySet<Int>(), vm.state.syncingIds)
        assertEquals(listOf(calendar), vm.state.calendars)
    }

    @Test
    fun `syncing an address book deleted elsewhere shows the error and drops it`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        server.deleteElsewhere(1)

        sync(vm)

        assertEquals(404, (vm.state.error as ApiError.Client).code)
        assertEquals(listOf(2), vm.books.map { it.id })
        assertEquals(emptySet<Int>(), vm.state.syncingContactIds)
    }

    // --- Deleting --------------------------------------------------------------------------------

    @Test
    fun `TC9 a deleted address book is removed, and only that one`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)

        vm.deleteContact(vm.book(1))
        advanceUntilIdle()

        assertEquals(listOf(1), server.deletes)
        assertEquals(listOf(work()), vm.books)
        assertNull(vm.state.error)
    }

    @Test
    fun `a failed delete keeps the address book, and can be repeated`() = test {
        listOf(serverError(), noConnection()).forEach { error ->
            val server = FakeContactSyncServer().apply { deleteError = error }
            val vm = opened(server)

            vm.deleteContact(vm.book(1))
            advanceUntilIdle()
            assertSame(error, vm.state.error)
            assertEquals(listOf(family()), vm.books)

            server.deleteError = null
            vm.deleteContact(vm.book(1))
            advanceUntilIdle()
            assertNull("the old error stays", vm.state.error)
            assertEquals(emptyList<Any>(), vm.books)
        }
    }

    @Test
    fun `a double tap on Delete sends one request and shows no error`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer().apply { deleteGate = gate }
        val vm = opened(server)
        val book = vm.book(1)

        vm.deleteContact(book)
        vm.deleteContact(book)
        advanceUntilIdle()
        vm.deleteContact(book)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        // A second request would be a 404 about an address book that is gone as asked.
        assertEquals(listOf(1), server.deletes)
        assertNull(vm.state.error)
        assertEquals(emptyList<Any>(), vm.books)
    }

    @Test
    fun `deleting one that was deleted elsewhere treats it as deleted and removes it`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        server.deleteElsewhere(1)

        vm.deleteContact(vm.book(1))
        advanceUntilIdle()

        assertEquals("a 404 is already gone", listOf(work()), vm.books)
        assertNull("a 404 is not an error", vm.state.error)
        assertEquals(listOf(1), server.deletes)
    }

    @Test
    fun `an address book deleted while it syncs does not come back`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer(listOf(family(), work())).apply { syncGates[1] = gate }
        val vm = opened(server)
        sync(vm)

        vm.deleteContact(vm.book(1))
        advanceUntilIdle()
        assertEquals(listOf(2), vm.books.map { it.id })
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(2), vm.books.map { it.id })
        assertEquals(emptySet<Int>(), vm.state.syncingContactIds)
    }

    // --- Secrets ---------------------------------------------------------------------------------

    @Test
    fun `a typed password is in no state, whatever happens to it`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        val states = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { states += it.toString() }
        }

        // Refused, saved, and cancelled after a refusal.
        server.updateError = serverError()
        edit(vm) { copy(password = NEW_PASSWORD) }
        server.updateError = null
        edit(vm) { copy(password = NEW_PASSWORD) }
        assertEquals(NEW_PASSWORD, server.passwords[1])
        server.createError = serverError()
        add(vm, newBook.copy(password = NEW_PASSWORD))
        vm.closeContactEditor()
        advanceUntilIdle()

        assertTrue("saw only ${states.size} states", states.size > 5)
        assertEquals(emptyList<String>(), states.filter { NEW_PASSWORD in it })
    }

    // --- Lost answers and overlapping reads -----------------------------------------------------

    @Test
    fun `an added address book whose answer is lost is found again and not added twice`() = test {
        listOf(serverError(), noConnection(), timeout()).forEach { error ->
            val server = FakeContactSyncServer().apply { lostAnswer = error }
            val vm = opened(server)

            add(vm, newBook)

            assertEquals(1, server.creates.size)
            assertNull("the form stays open", vm.state.contactEditor)
            assertEquals(listOf("Family", "Friends"), vm.books.map { it.name })
            assertEquals("its first sync", listOf(2), server.syncs)
        }
    }

    @Test
    fun `saving again after a lost answer looks before it adds`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        server.lostAnswer = timeout()
        server.listError = noConnection()
        add(vm, newBook)
        assertNotNull(vm.state.contactEditor?.error)
        server.lostAnswer = null

        vm.saveContact(newBook)
        advanceUntilIdle()

        assertEquals("added twice without looking", 1, server.creates.size)
        assertNotNull("the form closed blind", vm.state.contactEditor?.error)
        assertEquals(false, vm.state.contactEditor?.isSaving)

        server.listError = null
        vm.saveContact(newBook)
        advanceUntilIdle()

        assertEquals(1, server.creates.size)
        assertNull(vm.state.contactEditor)
        assertEquals(listOf("Family", "Friends"), vm.books.map { it.name })
    }

    @Test
    fun `an edit whose answer is lost shows what the server has now`() = test {
        val server = FakeContactSyncServer(listOf(work())).apply { lostAnswer = timeout() }
        val vm = opened(server)

        edit(vm, id = 2) { copy(name = "Office", password = NEW_PASSWORD, username = "drew") }

        assertEquals("Office", vm.book(2).name)
        assertTrue(vm.book(2).hasPassword)
        assertNotNull(vm.state.contactEditor?.error)
        assertEquals(
            "the form knows about the password",
            true,
            vm.state.contactEditor?.subscription?.hasPassword
        )
    }

    @Test
    fun `a delete whose answer is lost removes the row without an error`() = test {
        val server = FakeContactSyncServer().apply { lostAnswer = noConnection() }
        val vm = opened(server)

        vm.deleteContact(vm.book(1))
        advanceUntilIdle()

        assertEquals(emptyList<ContactSubscription>(), vm.books)
        assertNull(vm.state.error)
    }

    @Test
    fun `a list read before a delete does not bring the row back`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        val gate = CompletableDeferred<Unit>()
        server.listGate = gate
        vm.load()
        advanceUntilIdle()

        vm.deleteContact(vm.book(1))
        advanceUntilIdle()
        server.listGate = null
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("Work"), vm.books.map { it.name })
    }

    @Test
    fun `a list read before an add does not drop the new row`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        val gate = CompletableDeferred<Unit>()
        server.listGate = gate
        vm.load()
        advanceUntilIdle()
        server.listGate = null

        add(vm, newBook)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("Family", "Friends"), vm.books.map { it.name })
    }

    @Test
    fun `a sync without an answer is marked as possibly still running`() = test {
        listOf(timeout(), noConnection(), ApiError.Server(504, "")).forEach { error ->
            val server = FakeContactSyncServer().apply { syncError = error }
            val vm = opened(server)

            sync(vm)

            assertEquals("Family", vm.state.unconfirmedSyncName)
        }
        listOf(loginRefused(), serverError()).forEach { error ->
            val server = FakeContactSyncServer().apply { syncError = error }
            val vm = opened(server)

            sync(vm)

            assertNull(vm.state.unconfirmedSyncName)
        }
    }

    @Test
    fun `sync counts name their address book and go when it changes`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        sync(vm)
        assertEquals("Family", vm.state.lastContactSyncName)

        vm.deleteContact(vm.book(1))
        advanceUntilIdle()

        assertNull(vm.state.lastContactSyncResult)
    }

    // --- Saving again after a lost add ----------------------------------------------------------

    private val typedOnce = ContactSubscriptionForm(
        name = "Friends",
        url = "https://dav.example.com/friends/",
        username = "drew",
        password = "fake-typo"
    )

    /** Adds [typedOnce]; the server stores it, but neither the answer nor the list arrives. */
    private fun TestScope.lostAdd(server: FakeContactSyncServer): CalendarSyncViewModel {
        val vm = opened(server)
        server.lostAnswer = timeout()
        server.listError = noConnection()
        add(vm, typedOnce)
        server.lostAnswer = null
        server.listError = null
        return vm
    }

    private fun TestScope.again(vm: CalendarSyncViewModel, form: ContactSubscriptionForm) {
        vm.saveContact(form)
        advanceUntilIdle()
    }

    private fun FakeContactSyncServer.assertOneFriendsBook() =
        assertEquals(listOf(1, 2), books.map { it.id })

    @Test
    fun `a corrected password and switch are sent to the address book the lost add left`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)

        again(vm, typedOnce.copy(password = NEW_PASSWORD, syncEnabled = false))

        assertEquals(1, server.creates.size)
        server.assertOneFriendsBook()
        assertEquals(NEW_PASSWORD, server.passwords[2])
        assertFalse(server.book(2).syncEnabled)
        assertNull(vm.state.contactEditor)
        assertFalse(vm.book(2).syncEnabled)
    }

    @Test
    fun `a password removed before saving again is removed on the server`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)

        again(vm, typedOnce.copy(password = ""))

        server.assertOneFriendsBook()
        assertNull(server.passwords[2])
        assertNull(vm.state.contactEditor)
    }

    @Test
    fun `renaming in the same form changes the address book the lost add left`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)

        again(vm, typedOnce.copy(name = "Pals"))

        server.assertOneFriendsBook()
        assertEquals("Pals", server.book(2).name)
        assertNull(vm.state.contactEditor)
    }

    @Test
    fun `a refused or lost correction keeps the form open and adds nothing`() = test {
        listOf(serverError(), timeout()).forEach { error ->
            val server = FakeContactSyncServer()
            val vm = lostAdd(server)
            val corrected = typedOnce.copy(name = "Pals", password = NEW_PASSWORD)
            if (error is ApiError.Timeout) server.lostAnswer = error else server.updateError = error

            again(vm, corrected)

            assertNotNull("not saved, and not said", vm.state.contactEditor?.error)
            server.lostAnswer = null
            server.updateError = null
            again(vm, corrected)

            assertEquals(1, server.creates.size)
            server.assertOneFriendsBook()
            assertEquals(NEW_PASSWORD, server.passwords[2])
            assertNull(vm.state.contactEditor)
        }
    }

    @Test
    fun `a different address book added after closing the form is a new one`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)
        vm.closeContactEditor()

        add(vm, newBook.copy(name = "Club", url = "https://dav.example.com/club/"))

        assertEquals(listOf("Family", "Friends", "Club"), server.books.map { it.name })
    }

    @Test
    fun `an add is not sent while the list has never been read`() = test {
        val server = FakeContactSyncServer().apply { listError = noConnection() }
        val vm = opened(server)

        add(vm, newBook)

        assertEquals(emptyList<ContactSubscriptionInput>(), server.creates)
        assertNotNull(vm.state.contactEditor?.error)
    }

    @Test
    fun `an identical address book that was not read yet is not taken for the lost add`() = test {
        val server = FakeContactSyncServer(listOf(work())).apply { listError = noConnection() }
        val vm = opened(server)
        server.listError = null
        server.createError = noConnection()
        val same = ContactSubscriptionForm(name = "Work", url = work().url, password = NEW_PASSWORD)

        add(vm, same)

        assertNotNull("reported as saved", vm.state.contactEditor?.error)
        assertEquals(emptyList<Int>(), server.syncs)
    }

    // --- What a lost add leaves behind ----------------------------------------------------------

    @Test
    fun `a row renamed by a lost correction is not overwritten by a later add`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)
        val pals = typedOnce.copy(name = "Pals", url = "https://dav.example.com/pals/")
        server.lostAnswer = timeout()
        again(vm, pals)
        server.lostAnswer = null
        vm.closeContactEditor()

        add(vm, typedOnce)

        assertEquals(listOf("Family", "Pals", "Friends"), server.books.map { it.name })
        assertNull(vm.state.contactEditor)
    }

    @Test
    fun `two lost answers in the same form still leave one address book`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)
        server.lostAnswer = timeout()
        again(vm, typedOnce.copy(name = "Pals"))
        again(vm, typedOnce.copy(name = "Mates"))
        server.lostAnswer = null

        again(vm, typedOnce.copy(name = "Crew"))

        assertEquals(1, server.creates.size)
        assertEquals(listOf("Family", "Crew"), server.books.map { it.name })
        assertNull(vm.state.contactEditor)
    }

    @Test
    fun `a row changed elsewhere since the lost add is not overwritten`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)
        server.update(2, ContactSubscriptionInput(name = "Theirs", url = typedOnce.url))
        server.updates.clear()

        again(vm, typedOnce)

        assertEquals("Theirs", server.book(2).name)
        assertEquals(emptyList<FakeContactSyncServer.Update>(), server.updates)
        assertEquals(listOf("Family", "Theirs", "Friends"), server.books.map { it.name })
    }

    // --- A server that does not answer (issue #4038) --------------------------------------------

    /**
     * The next write is carried out but unanswered, and the list read after it is held until the
     * returned gate is completed.
     */
    private fun TestScope.holdRereadOf(
        server: FakeContactSyncServer,
        vm: CalendarSyncViewModel,
        form: ContactSubscriptionForm
    ): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        server.lostAnswer = timeout()
        server.listGate = gate
        vm.saveContact(form)
        runCurrent()
        server.lostAnswer = null
        server.listGate = null
        return gate
    }

    @Test
    fun `an unanswered add shows the error and can be closed while the list is read`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        vm.openContactEditor(null)
        val gate = holdRereadOf(server, vm, newBook)

        assertTrue(vm.state.contactEditor?.error is ApiError.Timeout)
        assertEquals(true, vm.state.contactEditor?.canClose)
        // Saving again waits for the read, or the same address book could be added twice.
        vm.saveContact(newBook)
        runCurrent()
        assertEquals(1, server.creates.size)

        vm.closeContactEditor()
        assertNull(vm.state.contactEditor)
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.contactEditor)
        assertEquals(listOf("Family", "Friends"), vm.books.map { it.name })
    }

    @Test
    fun `a late read of an earlier add leaves the next form alone`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        vm.openContactEditor(null)
        val gate = holdRereadOf(server, vm, newBook)
        vm.closeContactEditor()
        vm.openContactEditor(family())
        val second = vm.state.contactEditor

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(second, vm.state.contactEditor)
        assertEquals(listOf("Family", "Friends"), vm.books.map { it.name })
    }

    @Test
    fun `an add closed before it was found is not added twice`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        vm.openContactEditor(null)
        val gate = holdRereadOf(server, vm, newBook)
        vm.closeContactEditor()
        gate.complete(Unit)
        advanceUntilIdle()

        add(vm, newBook)

        assertEquals(1, server.creates.size)
        assertEquals(listOf("Family", "Friends"), server.books.map { it.name })
    }

    @Test
    fun `a late read of an earlier edit leaves the next form alone`() = test {
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        vm.openContactEditor(family())
        // Clearing the password makes the late read want to turn the switch off.
        val gate = holdRereadOf(server, vm, formOf(family()).copy(clearPassword = true))
        assertEquals(true, vm.state.contactEditor?.canClose)
        vm.closeContactEditor()
        vm.openContactEditor(work())
        val second = checkNotNull(vm.state.contactEditor)
        second.draft.clearPassword = true

        gate.complete(Unit)
        advanceUntilIdle()

        assertSame(second, vm.state.contactEditor)
        assertTrue(second.draft.clearPassword)
    }

    @Test
    fun `a save that finishes late does not close a newer form`() = test {
        listOf(null, family()).forEach { first ->
            val gate = CompletableDeferred<Unit>()
            val server = FakeContactSyncServer(listOf(family(), work()))
            val vm = opened(server)
            server.saveGate = gate
            vm.openContactEditor(first)
            vm.saveContact(first?.let(::formOf) ?: newBook)
            runCurrent()
            vm.openContactEditor(work())
            val second = vm.state.contactEditor

            gate.complete(Unit)
            advanceUntilIdle()

            assertSame(second, vm.state.contactEditor)
        }
    }

    @Test
    fun `a refusal that arrives late does not show in a newer form`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer(listOf(family(), work()))
        val vm = opened(server)
        server.saveGate = gate
        server.updateError = serverError()
        vm.openContactEditor(family())
        vm.saveContact(formOf(family()))
        runCurrent()
        vm.openContactEditor(work())
        val second = vm.state.contactEditor

        gate.complete(Unit)
        advanceUntilIdle()

        assertSame(second, vm.state.contactEditor)
    }

    /** The read after an unanswered write is given up, not waited for without end. */
    private fun TestScope.assertReadGivenUp(vm: CalendarSyncViewModel, start: Long) {
        advanceUntilIdle()
        assertEquals(false, vm.state.contactEditor?.isSaving)
        assertNotNull(vm.state.contactEditor?.error)
        assertTrue(vm.state.contactListFailed)
        assertTrue(currentTime - start <= MAX_REREAD_MILLIS)
    }

    @Test
    fun `the list read after an unanswered add is bounded`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        vm.openContactEditor(null)
        holdRereadOf(server, vm, newBook)

        assertReadGivenUp(vm, currentTime)
    }

    @Test
    fun `the list read after an unanswered edit is bounded`() = test {
        val server = FakeContactSyncServer()
        val vm = opened(server)
        vm.openContactEditor(family())
        holdRereadOf(server, vm, formOf(family()))

        assertReadGivenUp(vm, currentTime)
    }

    @Test
    fun `the reads around a repeated add are bounded`() = test {
        val server = FakeContactSyncServer()
        val vm = lostAdd(server)
        server.listGate = CompletableDeferred()

        // The look before adding again, then the look after a lost correction.
        vm.saveContact(typedOnce)
        assertReadGivenUp(vm, currentTime)

        server.listGate = null
        server.lostAnswer = timeout()
        val gate = CompletableDeferred<Unit>()
        server.saveGate = gate
        vm.saveContact(typedOnce.copy(name = "Pals"))
        runCurrent()
        server.listGate = CompletableDeferred()
        val start = currentTime
        gate.complete(Unit)
        runCurrent()
        assertEquals(true, vm.state.contactEditor?.canClose)
        assertReadGivenUp(vm, start)
    }

    private companion object {
        const val MAX_REREAD_MILLIS = 30_000L
    }
}
