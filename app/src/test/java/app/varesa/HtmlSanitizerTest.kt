package app.varesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerTest {

    @Test
    fun nullInputReturnsNull() {
        assertNull(HtmlSanitizer.sanitize(null))
    }

    @Test
    fun emptyInputReturnsNull() {
        assertNull(HtmlSanitizer.sanitize(""))
    }

    @Test
    fun blankInputReturnsNull() {
        assertNull(HtmlSanitizer.sanitize("   "))
    }

    @Test
    fun plainTextPassesThroughUnchanged() {
        assertEquals("Creator Name", HtmlSanitizer.sanitize("Creator Name"))
    }

    @Test
    fun namedHtmlEntitiesAreDecoded() {
        assertEquals("Tom & Jerry", HtmlSanitizer.sanitize("Tom &amp; Jerry"))
        assertEquals("a < b > c", HtmlSanitizer.sanitize("a &lt; b &gt; c"))
        assertEquals("she said \"hi\"", HtmlSanitizer.sanitize("she said &quot;hi&quot;"))
        assertEquals("it's", HtmlSanitizer.sanitize("it&apos;s"))
        assertEquals("non breaking space", HtmlSanitizer.sanitize("non&nbsp;breaking&nbsp;space"))
    }

    @Test
    fun decimalNumericEntitiesAreDecoded() {
        assertEquals("'", HtmlSanitizer.sanitize("&#39;"))
        assertEquals('"'.toString(), HtmlSanitizer.sanitize("&#34;"))
        assertEquals("©", HtmlSanitizer.sanitize("&#169;"))
    }

    @Test
    fun hexNumericEntitiesAreDecoded() {
        assertEquals("'", HtmlSanitizer.sanitize("&#x27;"))
        assertEquals("©", HtmlSanitizer.sanitize("&#xA9;"))
    }

    @Test
    fun nestedEntitiesResolveFully() {
        // &amp;lt; decodes to &lt; on the first pass, then to < on the second.
        assertEquals("<", HtmlSanitizer.sanitize("&amp;lt;"))
        assertEquals(">", HtmlSanitizer.sanitize("&amp;gt;"))
        assertEquals("&", HtmlSanitizer.sanitize("&amp;amp;"))
    }

    @Test
    fun htmlTagsAreStrippedAndNotRenderedAsText() {
        val raw = "<a href=\"https://commons.wikimedia.org/wiki/File:Example.jpg\">Creator Name</a>"
        assertEquals("Creator Name", HtmlSanitizer.sanitize(raw))

        val withAttributes = "<div class=\"credit\">Photo by <span>Someone</span></div>"
        assertEquals("Photo by Someone", HtmlSanitizer.sanitize(withAttributes))
    }

    @Test
    fun rawMarkupIsNeverReturnedAsAttributionText() {
        val raw = "<b>Bold</b> and <i>italic</i>"
        assertEquals("Bold and italic", HtmlSanitizer.sanitize(raw))
        assertTrue(HtmlSanitizer.sanitize(raw)!!.indexOf('<') == -1)
        assertTrue(HtmlSanitizer.sanitize(raw)!!.indexOf('>') == -1)
    }

    @Test
    fun whitespaceIsCollapsedAndTrimmed() {
        assertEquals("Creator Name", HtmlSanitizer.sanitize("  Creator    Name  "))
        assertEquals("one two three", HtmlSanitizer.sanitize("one\n\t\n  two   \nthree"))
    }

    @Test
    fun unknownEntitiesAreLeftUntouched() {
        // &xyz; is not a known named/numeric entity and must not be invented.
        assertEquals("unknown &xyz; here", HtmlSanitizer.sanitize("unknown &xyz; here"))
    }

    @Test
    fun combinedCommonsStyleMetadataIsSanitised() {
        val raw = "Artist: &lt;a href=\"/wiki/User:Example\"&gt;Example User&lt;/a&gt; (&amp; Credit)"
        assertEquals("Artist: Example User (& Credit)", HtmlSanitizer.sanitize(raw))
    }

    @Test
    fun markupBetweenEntitiesIsStrippedAfterDecoding() {
        // Encoded tag &lt;b&gt; becomes <b> then is stripped.
        assertEquals("Hello World", HtmlSanitizer.sanitize("&lt;b&gt;Hello&lt;/b&gt; World"))
    }

    @Test
    fun resultThatIsOnlyMarkupReturnsNull() {
        assertNull(HtmlSanitizer.sanitize("<b></b>"))
        assertNull(HtmlSanitizer.sanitize("<div><span></span></div>"))
    }
}
