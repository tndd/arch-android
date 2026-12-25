package ai.muse.archproto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebErrorPageTest {

    @Test
    fun buildHtml_escapesHostUrlAndDescription() {
        val html = WebErrorPage.buildHtml(
            failingUrl = "https://example.com/search?q=<script>'alert(1)'</script>",
            errorCode = -2,
            description = "ERR_NAME_NOT_RESOLVED <b>bad</b>"
        )
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("<b>bad</b>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("data-url=\"https://example.com/search?q=&lt;script&gt;&#39;alert(1)&#39;&lt;/script&gt;\""))
        assertTrue(html.contains("code: -2"))
    }
}
