package com.mycorrhizal.crm.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #3238: errors are indefinite, with an explicit dismiss action. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ErrorSnackbarTest {

    @Test
    fun `an error snackbar stays until dismissed`() = runBlocking {
        val host = SnackbarHostState()
        var result: SnackbarResult? = null
        val job = launch { result = host.showErrorSnackbar("Save failed") }
        yield()

        val visuals = host.currentSnackbarData?.visuals
        assertEquals("Save failed", visuals?.message)
        assertEquals(SnackbarDuration.Indefinite, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)

        host.currentSnackbarData?.dismiss()
        job.join()
        assertEquals(SnackbarResult.Dismissed, result)
    }
}
