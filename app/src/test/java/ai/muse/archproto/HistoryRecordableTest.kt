package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryRecordableTest {
    @Test fun webPages_areRecorded() {
        assertTrue(isHistoryRecordableUrl("https://example.com/a"))
        assertTrue(isHistoryRecordableUrl("http://localhost:8080/"))
    }

    @Test fun internalAndInlinePages_areNotRecorded() {
        listOf("", "about:blank", "about:srcdoc", "data:text/html,x", NEW_TAB_URL).forEach {
            assertFalse(it, isHistoryRecordableUrl(it))
        }
    }
}
