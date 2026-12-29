package app.zenten.vault.ui.onboarding

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RepeatedScanFilterTest {
    @Test
    fun different_codes_pass_immediately_and_only_repeats_wait() {
        val filter = RepeatedScanFilter(repeatAfterMillis = 1_000)

        assertTrue(filter.accept("part 1", 5_000))
        assertFalse(filter.accept("part 1", 5_100))
        // The next part of a key must not be held back by the one before it.
        assertTrue(filter.accept("part 2", 5_150))
        assertFalse(filter.accept("part 2", 6_149))
        assertTrue(filter.accept("part 2", 6_150))
    }
}
