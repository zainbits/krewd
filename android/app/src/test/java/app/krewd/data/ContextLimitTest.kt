package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ContextLimitTest {
    @Test
    fun `tokens read short`() = assertEquals(listOf("400k", "1M", "350k", "100k"), listOf(400_000, 1_000_000, 350_000, 100_000).map(::tokensShort))

    @Test
    fun `the card says what is used, the window and what is left`() {
        assertEquals("100,000 of 400,000 tokens · 300,000 left", contextLine(100_000, 400_000))
        assertEquals("310,000 of 300,000 tokens · 0 left", contextLine(310_000, 300_000))
    }
}
