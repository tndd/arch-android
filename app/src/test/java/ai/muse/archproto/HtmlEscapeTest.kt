package ai.muse.archproto

import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlEscapeTest {
    @Test fun escapesMarkupAndQuotes() {
        assertEquals("&lt;a b=&quot;&amp;&#39;&quot;&gt;", escapeHtml("<a b=\"&'\">"))
    }
}
