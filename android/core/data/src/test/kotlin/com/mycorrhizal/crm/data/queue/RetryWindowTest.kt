package com.mycorrhizal.crm.data.queue

import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test

class RetryWindowTest {

    private val sent = 1_000_000_000_000L

    private fun hours(value: Long) = Duration.ofHours(value).toMillis()
    private fun minutes(value: Long) = Duration.ofMinutes(value).toMillis()

    private fun past(window: Int?, retention: Int?, age: Long) =
        RetryWindow.isPast(sent, window, retention, sent + age)

    @Test
    fun `the window ends a margin before the server forgets the key`() {
        // retention hours to the last safe age: an eighth of the window, at most one hour
        val boundaries = mapOf(
            4 to hours(4) - minutes(30),
            8 to hours(7),
            24 to hours(23)
        )
        boundaries.forEach { (window, boundary) ->
            assertEquals("$window h before", false, past(window, window, boundary - 1))
            assertEquals("$window h at", true, past(window, window, boundary))
            assertEquals("$window h after", true, past(window, window, boundary + 1))
        }
    }

    @Test
    fun `a server that never purges has no end`() {
        assertEquals(false, past(0, 0, hours(10_000)))
        assertEquals(false, past(0, 0, 0))
    }

    @Test
    fun `the shorter of the first and the current retention counts`() {
        assertEquals(true, past(24, 4, hours(5)))
        assertEquals(true, past(4, 24, hours(5)))
        assertEquals(false, past(0, 24, hours(22)))
        assertEquals(true, past(0, 24, hours(23)))
        assertEquals(true, past(24, 0, hours(23)))
        assertEquals(false, past(24, 0, hours(23) - 1))
    }

    @Test
    fun `an unknown retention is past`() {
        assertEquals(true, past(null, 24, 0))
        assertEquals(true, past(24, null, 0))
        assertEquals(true, past(null, null, 0))
    }

    @Test
    fun `a clock before the first send is past`() {
        assertEquals(true, past(24, 24, -1))
        assertEquals(true, past(0, 0, -1))
    }
}
