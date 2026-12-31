package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryVisitTrackerTest {
    private val a = "https://example.com/a"
    private val b = "https://example.com/b"

    private fun loaded(index: Int = 0) = HistoryVisitTracker().apply {
        onPageStarted()
        assertFalse("読み込み中は完了を待つ", onUrlCommitted(a, index, null))
        assertTrue(onPageFinished(a, quiet = false))
    }

    @Test fun pushStateIsVisit_replaceStateIsNot() {
        val tracker = loaded()
        assertTrue(tracker.onUrlCommitted(b, 1, a))
        assertFalse(tracker.onUrlCommitted("$b?pos=1", 1, a))
        assertTrue("ページ内の戻る", tracker.onUrlCommitted(a, 0, null))
    }

    @Test fun pushStateAtHistoryLimit_isStillVisit() {
        val tracker = loaded(index = 49)
        assertFalse(tracker.onUrlCommitted("$a?pos=1", 49, "https://example.com/old"))
        assertTrue(tracker.onUrlCommitted(b, 49, "$a?pos=1"))
    }

    @Test fun failedPageCommittedAfterFinish_isSkipped() {
        val tracker = loaded()
        tracker.onPageStarted()
        tracker.onPageFailed(b)
        assertFalse(tracker.onPageFinished(b, quiet = false))
        assertFalse(tracker.onUrlCommitted(b, 1, a))
        assertTrue("以後のページ内の移動は記録する", tracker.onUrlCommitted("$b/next", 2, b))
    }

    @Test fun failedAndQuietLoadsAreSkippedOnce() {
        val tracker = HistoryVisitTracker()
        tracker.onPageFailed(a)
        assertFalse(tracker.onPageFinished(a, quiet = false))
        assertTrue("再試行に成功したら記録する", tracker.onPageFinished(a, quiet = false))
        assertFalse(tracker.onPageFinished(a, quiet = true))
        assertFalse(tracker.onPageFinished("about:blank", quiet = false))
    }
}
