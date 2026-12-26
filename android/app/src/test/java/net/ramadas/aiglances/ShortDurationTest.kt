package net.ramadas.aiglances

import net.ramadas.aiglances.ui.shortDuration
import org.junit.Assert.assertEquals
import org.junit.Test

class ShortDurationTest {
    private val minute = 60_000L
    private val hour = 60 * minute

    @Test
    fun `minutes below an hour, and never 0 or 60`() {
        assertEquals("1m", shortDuration(1))
        assertEquals("59m", shortDuration(59 * minute))
        assertEquals("1h", shortDuration(59 * minute + 1))
        assertEquals("1h", shortDuration(60 * minute))
    }

    @Test
    fun `hours up to 36`() {
        assertEquals("12h", shortDuration(12 * hour))
        assertEquals("25h", shortDuration(25 * hour))
        assertEquals("36h", shortDuration(36 * hour))
    }

    @Test
    fun `the nearest number of days above 36 hours`() {
        assertEquals("2d", shortDuration(36 * hour + 1))
        assertEquals("2d", shortDuration(60 * hour - minute))
        assertEquals("3d", shortDuration(60 * hour))
        assertEquals("4d", shortDuration(96 * hour))
        assertEquals("6d", shortDuration(144 * hour))
    }
}
