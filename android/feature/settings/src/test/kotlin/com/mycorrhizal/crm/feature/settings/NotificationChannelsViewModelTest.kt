package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.NotificationSettingsRepository
import com.mycorrhizal.crm.model.network.NotificationChannelHealth
import com.mycorrhizal.crm.model.network.NotificationConfig
import com.mycorrhizal.crm.model.network.NotificationConfigInput
import com.mycorrhizal.crm.model.network.NotificationHealth
import com.mycorrhizal.crm.model.network.NotificationReenableRequest
import com.mycorrhizal.crm.model.network.NotificationReenableResult
import com.mycorrhizal.crm.model.network.NotificationTestResult
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NotificationChannelsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<NotificationSettingsRepository>().also {
        // Delivery health is optional (an older server has no endpoint): default to "absent".
        coEvery { it.health() } returns Result.failure(IllegalStateException("not found"))
    }

    private fun config(
        ntfyUrl: String = "",
        ntfyTopic: String = "",
        notifyNtfy: Boolean = false,
        ntfyHasToken: Boolean = false,
        gotifyUrl: String = "",
        gotifyHasToken: Boolean = false,
        notifyGotify: Boolean = false
    ) = NotificationConfig(
        ntfyUrl = ntfyUrl,
        ntfyTopic = ntfyTopic,
        notifyNtfy = notifyNtfy,
        ntfyHasToken = ntfyHasToken,
        gotifyUrl = gotifyUrl,
        gotifyHasToken = gotifyHasToken,
        notifyGotify = notifyGotify
    )

    @Test
    fun `load populates the config into the editable state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(
            config(
                ntfyUrl = "https://ntfy.sh",
                ntfyTopic = "reminders",
                notifyNtfy = true,
                gotifyUrl = "http://gotify:8080",
                gotifyHasToken = true,
                notifyGotify = true
            )
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(!state.isLoading)
        assertEquals("https://ntfy.sh", state.ntfyUrl)
        assertEquals("reminders", state.ntfyTopic)
        assertTrue(state.notifyNtfy)
        assertTrue(state.gotifyHasToken)
        assertTrue(state.notifyGotify)
    }

    @Test
    fun `load failure surfaces the load error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.config() } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.loadError is ApiError.Server)
    }

    @Test
    fun `save round-trips the config and clears the token field semantics`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.config() } returns Result.success(config())
            coEvery { repository.save(any()) } returns Result.success(
                config(ntfyUrl = "https://ntfy.sh", ntfyTopic = "t", notifyNtfy = true)
            )
            val vm = NotificationChannelsViewModel(repository)
            advanceUntilIdle()

            vm.onNtfyUrlChange("https://ntfy.sh")
            vm.onNtfyTopicChange("t")
            vm.onNotifyNtfyChange(true)
            vm.save()
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.save(any()) }
            val state = vm.uiState.value
            assertEquals("https://ntfy.sh", state.ntfyUrl)
            assertTrue(state.notifyNtfy)
            assertNull(state.saveError?.message)
        }

    @Test
    fun `a typed gotify token is sent on save and cleared from state afterwards`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val captured =
                mutableListOf<com.mycorrhizal.crm.model.network.NotificationConfigInput>()
            coEvery { repository.config() } returns Result.success(config())
            coEvery { repository.save(any()) } answers {
                captured.add(firstArg())
                Result.success(
                    config(
                        gotifyUrl = "http://gotify:8080",
                        gotifyHasToken = true,
                        notifyGotify = true
                    )
                )
            }
            val vm = NotificationChannelsViewModel(repository)
            advanceUntilIdle()

            vm.onGotifyUrlChange("http://gotify:8080")
            vm.onGotifyTokenChange("tok-123")
            vm.onNotifyGotifyChange(true)
            vm.save()
            advanceUntilIdle()

            // The token reaches the server exactly once, then is dropped from state.
            assertEquals("tok-123", captured.last().gotifyToken)
            assertEquals("", vm.uiState.value.gotifyToken)
            assertTrue(vm.uiState.value.gotifyHasToken)
        }

    @Test
    fun `a typed ntfy token is sent on save and cleared from state afterwards`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val captured =
                mutableListOf<com.mycorrhizal.crm.model.network.NotificationConfigInput>()
            coEvery { repository.config() } returns Result.success(config())
            coEvery { repository.save(any()) } answers {
                captured.add(firstArg())
                Result.success(config(ntfyUrl = "https://ntfy.example.com", ntfyHasToken = true))
            }
            val vm = NotificationChannelsViewModel(repository)
            advanceUntilIdle()

            vm.onNtfyUrlChange("https://ntfy.example.com")
            vm.onNtfyTokenChange("tk_abc")
            vm.save()
            advanceUntilIdle()

            assertEquals("tk_abc", captured.last().ntfyToken)
            assertEquals(null, captured.last().clearNtfyToken)
            assertEquals("", vm.uiState.value.ntfyToken)
            assertTrue(vm.uiState.value.ntfyHasToken)
        }

    @Test
    fun `removing the ntfy token sends the clear flag and not the token`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val captured =
                mutableListOf<com.mycorrhizal.crm.model.network.NotificationConfigInput>()
            coEvery { repository.config() } returns Result.success(config(ntfyHasToken = true))
            coEvery { repository.save(any()) } answers {
                captured.add(firstArg())
                Result.success(config(ntfyHasToken = false))
            }
            val vm = NotificationChannelsViewModel(repository)
            advanceUntilIdle()

            vm.onNtfyTokenChange("typed")
            vm.onClearNtfyToken()
            vm.save()
            advanceUntilIdle()

            assertEquals(true, captured.last().clearNtfyToken)
            assertEquals(null, captured.last().ntfyToken)
            assertEquals(false, vm.uiState.value.ntfyHasToken)
            assertEquals(false, vm.uiState.value.clearNtfyToken)
        }

    @Test
    fun `saved urls follow load and successful save for token re-entry hints`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(
            config(
                ntfyUrl = "https://ntfy.sh",
                gotifyUrl = "http://gotify:8080",
                gotifyHasToken = true
            )
        )
        coEvery { repository.save(any()) } returns Result.success(
            config(
                ntfyUrl = "https://ntfy.sh",
                gotifyUrl = "http://other:8080",
                gotifyHasToken = true
            )
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        assertEquals("https://ntfy.sh", vm.uiState.value.ntfySavedUrl)
        assertEquals("http://gotify:8080", vm.uiState.value.gotifySavedUrl)

        vm.onGotifyUrlChange("http://other:8080")
        assertEquals("http://gotify:8080", vm.uiState.value.gotifySavedUrl)

        vm.save()
        advanceUntilIdle()
        assertEquals("http://other:8080", vm.uiState.value.gotifySavedUrl)
    }

    @Test
    fun `save failure surfaces the save error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery {
            repository.save(
                any()
            )
        } returns Result.failure(ApiError.Client(400, "Invalid URL"))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onNtfyUrlChange("not-a-url")
        vm.save()
        advanceUntilIdle()

        assertEquals("Invalid URL", vm.uiState.value.saveError?.message)
    }

    @Test
    fun `test reports success distinctly`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(config())
        coEvery {
            repository.test(
                "ntfy"
            )
        } returns Result.success(NotificationTestResult(ok = true))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onNtfyUrlChange("https://ntfy.sh")
        vm.onNtfyTopicChange("t")
        vm.onNotifyNtfyChange(true)
        vm.test("ntfy")
        advanceUntilIdle()

        val outcome = vm.uiState.value.testResult["ntfy"]
        assertTrue(outcome?.ok == true)
        assertNull(outcome?.error)
        assertNull(vm.uiState.value.testingChannel)
    }

    @Test
    fun `test reports a diagnosed failure distinctly`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(config())
        coEvery { repository.test("gotify") } returns Result.success(
            NotificationTestResult(ok = false, reason = "not_configured")
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onGotifyUrlChange("http://gotify:8080")
        vm.onNotifyGotifyChange(true)
        vm.test("gotify")
        advanceUntilIdle()

        val outcome = vm.uiState.value.testResult["gotify"]
        assertTrue(outcome?.ok == false)
        assertEquals("not_configured", outcome?.reason)
    }

    @Test
    fun `test surfaces a transport failure as a failed outcome`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(config())
        coEvery { repository.test("ntfy") } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onNtfyUrlChange("https://ntfy.sh")
        vm.onNtfyTopicChange("t")
        vm.test("ntfy")
        advanceUntilIdle()

        val outcome = vm.uiState.value.testResult["ntfy"]
        assertTrue(outcome?.ok == false)
        assertTrue(outcome?.error is ApiError.Server)
    }

    @Test
    fun `test never runs when the pre-test save fails - the save error is the test result`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.config() } returns Result.success(config())
            coEvery {
                repository.save(
                    any()
                )
            } returns Result.failure(ApiError.Client(400, "Invalid URL"))
            val vm = NotificationChannelsViewModel(repository)
            advanceUntilIdle()

            vm.onNtfyUrlChange("not-a-url")
            vm.onNotifyNtfyChange(true)
            vm.test("ntfy")
            advanceUntilIdle()

            val outcome = vm.uiState.value.testResult["ntfy"]
            assertTrue(outcome?.ok == false)
            assertEquals("Invalid URL", outcome?.error?.message)
            coVerify(exactly = 0) { repository.test(any()) }
        }

    @Test
    fun `editing a field clears a stale test result`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(config())
        coEvery {
            repository.test(
                "ntfy"
            )
        } returns Result.success(NotificationTestResult(ok = true))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onNtfyUrlChange("https://ntfy.sh")
        vm.onNtfyTopicChange("t")
        vm.onNotifyNtfyChange(true)
        vm.test("ntfy")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.testResult.containsKey("ntfy"))

        vm.onNtfyUrlChange("https://ntfy.sh/2")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.testResult.isEmpty())
    }

    private fun health(vararg channels: NotificationChannelHealth) =
        NotificationHealth(autoDisableEnabled = true, channels = channels.toList())

    @Test
    fun `health loads alongside the config and stays null on an older server`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val older = NotificationChannelsViewModel(repository)
        advanceUntilIdle()
        assertNull(older.uiState.value.health)
        assertTrue(!older.uiState.value.isLoading)

        coEvery { repository.health() } returns Result.success(
            health(
                NotificationChannelHealth(
                    channel = "ntfy",
                    state = "failing",
                    consecutiveFailures = 4
                )
            )
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()
        assertEquals("failing", vm.uiState.value.health?.channels?.single()?.state)
    }

    @Test
    fun `reenable sends the target, shows the refreshed health and reports the test`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val request = slot<NotificationReenableRequest>()
        coEvery { repository.reenable(capture(request)) } returns Result.success(
            NotificationReenableResult(
                ok = true,
                health = health(NotificationChannelHealth(channel = "push", state = "ok"))
            )
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.reenable("push", "fcm", 9)
        advanceUntilIdle()

        assertEquals(NotificationReenableRequest("push", "fcm", 9), request.captured)
        val state = vm.uiState.value
        assertNull(state.reenablingKey)
        assertEquals("ok", state.health?.channels?.single()?.state)
        assertTrue(state.reenableOutcome!!.ok)
        assertEquals("push:fcm:9", state.reenableOutcome.key)
    }

    @Test
    fun `a failed re-enable test is reported and a failed request keeps the old health`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.health() } returns Result.success(
            health(NotificationChannelHealth(channel = "ntfy", state = "disabled"))
        )
        coEvery { repository.reenable(any()) } returnsMany listOf(
            Result.success(
                NotificationReenableResult(ok = false, reason = "unreachable", health = null)
            ),
            Result.failure(RuntimeException("offline"))
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.reenable("ntfy")
        advanceUntilIdle()
        assertTrue(!vm.uiState.value.reenableOutcome!!.ok)
        assertEquals("unreachable", vm.uiState.value.reenableOutcome!!.reason)
        assertEquals("disabled", vm.uiState.value.health?.channels?.single()?.state)

        vm.reenable("ntfy")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.reenableOutcome!!.error != null)
        assertEquals("disabled", vm.uiState.value.health?.channels?.single()?.state)
    }

    @Test
    fun `a second re-enable while one is running is ignored`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.reenable(any()) } coAnswers {
            gate.await()
            Result.success(NotificationReenableResult(ok = true))
        }
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.reenable("ntfy")
        runCurrent()
        vm.reenable("gotify")
        runCurrent()
        assertEquals("ntfy", vm.uiState.value.reenablingKey)
        gate.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.reenable(any()) }
    }

    @Test
    fun `a successful save reloads delivery health so the reset channel is shown`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(
            config(gotifyUrl = "http://gotify:8080", notifyGotify = true)
        )
        coEvery { repository.health() } returnsMany listOf(
            Result.success(
                health(
                    NotificationChannelHealth(
                        channel = "gotify",
                        state = "failing",
                        consecutiveFailures = 4,
                        reason = "auth_rejected"
                    )
                )
            ),
            Result.success(
                health(
                    NotificationChannelHealth(
                        channel = "gotify",
                        state = "ok",
                        consecutiveFailures = 0
                    )
                )
            )
        )
        coEvery { repository.save(any()) } returns Result.success(
            config(gotifyUrl = "http://gotify.example:8080", notifyGotify = true)
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()
        assertEquals("failing", vm.uiState.value.health?.channels?.single()?.state)

        vm.onGotifyUrlChange("http://gotify.example:8080")
        vm.onGotifyTokenChange("tok-123")
        vm.save()
        advanceUntilIdle()

        val gotify = vm.uiState.value.health?.channels?.single()
        assertEquals("ok", gotify?.state)
        assertEquals(0, gotify?.consecutiveFailures)
        coVerify(exactly = 2) { repository.health() }
    }

    // #4178: a failed load leaves the form blank; a full-config PUT of it would clear the server's.
    @Test
    fun `a failed load does not let Save clear the stored notification config`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.config() } returns Result.failure(ApiError.Server(500, "boom"))
            coEvery { repository.save(any()) } returns Result.success(config())
            val vm = NotificationChannelsViewModel(repository)
            advanceUntilIdle()

            vm.save()
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.save(any()) }
        }

    @Test
    fun `test after a failed load sends no request`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.config() } returns Result.failure(ApiError.Server(500, "boom"))
        coEvery { repository.save(any()) } returns Result.success(config())
        coEvery { repository.test(any()) } returns Result.success(NotificationTestResult(ok = true))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.test("ntfy")
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.save(any()) }
        coVerify(exactly = 0) { repository.test(any()) }
    }

    @Test
    fun `dismissing the load error does not unlock Save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.failure(ApiError.Server(500, "boom"))
        coEvery { repository.save(any()) } returns Result.success(config())
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onSaveErrorShown()
        vm.save()
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.save(any()) }
        assertTrue(vm.uiState.value.loadError is ApiError.Server)
    }

    @Test
    fun `a successful retry populates the form and enables Save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returnsMany listOf(
            Result.failure(ApiError.Server(500, "boom")),
            Result.success(config(ntfyUrl = "https://ntfy.sh"))
        )
        coEvery { repository.save(any()) } returns Result.success(config())
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.load()
        advanceUntilIdle()
        assertEquals("https://ntfy.sh", vm.uiState.value.ntfyUrl)
        vm.save()
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.save(any()) }
    }

    // #4179
    @Test
    fun `test applies the config the pre-test save stored`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(
            config(
                ntfyUrl = "https://ntfy.sh",
                ntfyTopic = "t",
                notifyNtfy = true,
                ntfyHasToken = true
            )
        )
        coEvery { repository.test("ntfy") } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onNtfyUrlChange(" https://ntfy.sh ")
        vm.onNtfyTopicChange("t")
        vm.onNtfyTokenChange("tk_abc")
        vm.test("ntfy")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.ntfyHasToken)
        assertEquals("", state.ntfyToken)
        assertEquals("https://ntfy.sh", state.ntfyUrl)
        assertTrue(state.notifyNtfy)
        assertTrue(state.testResult["ntfy"]?.ok == false)
        // The pre-test save can reset a failure state, so health is re-read (init + save).
        coVerify(exactly = 2) { repository.health() }
    }

    @Test
    fun `clearing a stored token via Test updates the remove state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config(ntfyHasToken = true))
        coEvery { repository.save(any()) } returns Result.success(config(ntfyHasToken = false))
        coEvery { repository.test("ntfy") } returns Result.success(
            NotificationTestResult(ok = true)
        )
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onClearNtfyToken()
        vm.test("ntfy")
        advanceUntilIdle()

        assertTrue(!vm.uiState.value.clearNtfyToken)
        assertTrue(!vm.uiState.value.ntfyHasToken)
    }

    @Test
    fun `a test while a save is running does not start a second save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.save(any()) } coAnswers {
            gate.await()
            Result.success(config())
        }
        coEvery { repository.test(any()) } returns Result.success(NotificationTestResult(ok = true))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.save()
        vm.test("ntfy")
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.save(any()) }
        coVerify(exactly = 0) { repository.test(any()) }
    }

    @Test
    fun `a save while a test is running does not start a second save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(config())
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.test(any()) } coAnswers {
            gate.await()
            Result.success(NotificationTestResult(ok = true))
        }
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.test("ntfy")
        runCurrent()
        vm.save()
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.save(any()) }
    }

    // #4180
    private fun ntfyHealth(state: String) =
        health(NotificationChannelHealth(channel = "ntfy", state = state))

    private fun gatedHealth(vararg gates: CompletableDeferred<Result<NotificationHealth>>) {
        var call = 0
        coEvery { repository.health() } coAnswers { gates[call++].await() }
    }

    private fun NotificationChannelsViewModel.healthState() =
        uiState.value.health?.channels?.single()?.state

    @Test
    fun `an older delivery-health answer does not overwrite a newer one`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.save(any()) } returns Result.success(config())
        val older = CompletableDeferred<Result<NotificationHealth>>()
        val newer = CompletableDeferred<Result<NotificationHealth>>()
        gatedHealth(older, newer)
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()
        newer.complete(Result.success(ntfyHealth("ok")))
        advanceUntilIdle()
        older.complete(Result.success(ntfyHealth("failing")))
        advanceUntilIdle()

        assertEquals("ok", vm.healthState())
    }

    @Test
    fun `a failed newer health request does not let the older answer in`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val older = CompletableDeferred<Result<NotificationHealth>>()
        val newer = CompletableDeferred<Result<NotificationHealth>>()
        gatedHealth(older, newer)
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.loadHealth()
        advanceUntilIdle()
        newer.complete(Result.failure(ApiError.Server(500, "boom")))
        advanceUntilIdle()
        older.complete(Result.success(ntfyHealth("failing")))
        advanceUntilIdle()

        assertNull(vm.uiState.value.health)
    }

    @Test
    fun `re-enable's refreshed health wins over an in-flight older read`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.reenable(any()) } returns Result.success(
            NotificationReenableResult(ok = true, health = ntfyHealth("ok"))
        )
        val older = CompletableDeferred<Result<NotificationHealth>>()
        gatedHealth(older)
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.reenable("ntfy")
        advanceUntilIdle()
        older.complete(Result.success(ntfyHealth("disabled")))
        advanceUntilIdle()

        assertEquals("ok", vm.healthState())
    }

    @Test
    fun `a re-enable without health does not discard an in-flight read`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        coEvery { repository.reenable(any()) } returns Result.success(
            NotificationReenableResult(ok = false, health = null)
        )
        val inFlight = CompletableDeferred<Result<NotificationHealth>>()
        gatedHealth(inFlight)
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.reenable("ntfy")
        advanceUntilIdle()
        inFlight.complete(Result.success(ntfyHealth("disabled")))
        advanceUntilIdle()

        assertEquals("disabled", vm.healthState())
    }

    // --- Issue #4412: the account-wide push switch ---

    private fun savedInputs(answer: NotificationConfig): List<NotificationConfigInput> {
        val sent = mutableListOf<NotificationConfigInput>()
        coEvery { repository.save(capture(sent)) } returns Result.success(answer)
        return sent
    }

    @Test
    fun `4412 the stored push choice is loaded and an untouched save keeps it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config().copy(notifyPush = true))
        val sent = savedInputs(config().copy(notifyPush = true))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.notifyPush)

        vm.save()
        advanceUntilIdle()

        assertEquals(true, sent.single().notifyPush)
        assertTrue(vm.uiState.value.notifyPush)
    }

    @Test
    fun `4412 push can be switched on and off and Save sends the choice`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val sent = savedInputs(config().copy(notifyPush = true))
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.onNotifyPushChange(true)
        assertTrue(vm.uiState.value.notifyPush)
        vm.save()
        advanceUntilIdle()
        vm.onNotifyPushChange(false)
        vm.save()
        advanceUntilIdle()

        assertEquals(listOf(true, false), sent.map { it.notifyPush })
    }

    // Push is the user's choice: it is off until switched on, and a save says so.
    @Test
    fun `4412 push stays off until the user switches it on`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.config() } returns Result.success(config())
        val sent = savedInputs(config())
        val vm = NotificationChannelsViewModel(repository)
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertEquals(false, sent.single().notifyPush)
        assertEquals(false, vm.uiState.value.notifyPush)
    }
}
