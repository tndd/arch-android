package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenInsetsTest {
    @Test
    fun pageBottom_growsOnlyWhileTypingInPage() {
        val insets = ScreenInsets(bottom = 63, ime = 900)
        assertEquals(900, insets.pageBottom(typingInPage = true))
        assertEquals(63, insets.pageBottom(typingInPage = false))
        assertEquals(63, insets.copy(ime = 0).pageBottom(typingInPage = true))
    }
}
