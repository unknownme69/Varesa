package app.varesa

import java.util.regex.Pattern

/**
 * Sanitizes free-text metadata returned by Wikimedia Commons extmetadata.
 *
 * Commons fields (Artist, Credit, ImageDescription, etc.) frequently contain raw
 * HTML markup and HTML entities (for example `<a href="...">Creator</a>`,
 * `&amp;`, `&#39;`, `&quot;`). Rendering them verbatim would expose markup to users
 * and can mangle attribution. This helper decodes entities, strips any remaining
 * markup, and collapses whitespace. It is pure Kotlin with no Android dependency so
 * it can be unit tested on the host JVM.
 *
 * Decoding happens before stripping so that encoded markup such as
 * `&lt;b&gt;text&lt;/b&gt;` is decoded to `<b>text</b>` and then stripped, rather than
 * being left as literal entity text. Unknown entities are left untouched rather than
 * invented.
 */
object HtmlSanitizer {

    // Only genuine HTML tags are stripped: an opening angle bracket followed by
    // an optional closing slash and a real tag name, then any attributes up to
    // the closing angle bracket. Ordinary comparison text such as "a < b > c"
    // contains no tag name and is therefore preserved.
    private val htmlTag = Pattern.compile("</?[A-Za-z][^>]*>")
    private val namedEntity = Pattern.compile("&(amp|lt|gt|quot|apos|nbsp);")
    private val decimalEntity = Pattern.compile("&#(\\d+);")
    private val hexEntity = Pattern.compile("&#x([0-9a-fA-F]+);")

    private val namedEntities = mapOf(
        "amp" to '&',
        "lt" to '<',
        "gt" to '>',
        "quot" to '"',
        "apos" to '\'',
        "nbsp" to ' ',
    )

    /**
     * Decodes HTML entities, strips markup, collapses whitespace, and returns null
     * when the result is blank. Returns null for null input.
     */
    fun sanitize(text: String?): String? =
        text?.let { decodeEntities(it) }
            ?.let { stripTags(it) }
            ?.let { collapseWhitespace(it) }
            ?.takeUnless { it.isBlank() }

    private fun decodeEntities(text: String): String {
        var result = text
        var changed = true
        var guard = 0
        // Repeat until stable so nested entities such as &amp;lt; resolve fully,
        // bounded to prevent runaway loops on pathological input.
        while (changed && guard < 10) {
            changed = false
            guard++
            // Kotlin Regex.replace is pure stdlib and carries no Android API
            // level restriction, unlike Matcher.replaceAll(Function) which
            // lint flags as requiring API 34 while minSdk is 26.
            result = namedEntity.toRegex().replace(result) { match ->
                namedEntities[match.groupValues[1]]?.let { changed = true; it.toString() } ?: match.value
            }
            result = decimalEntity.toRegex().replace(result) { match ->
                match.groupValues[1].toIntOrNull()?.let { changed = true; it.toChar().toString() } ?: match.value
            }
            result = hexEntity.toRegex().replace(result) { match ->
                match.groupValues[1].toIntOrNull(16)?.let { changed = true; it.toChar().toString() } ?: match.value
            }
        }
        return result
    }

    private fun stripTags(text: String): String =
        htmlTag.matcher(text).replaceAll(" ")

    private fun collapseWhitespace(text: String): String =
        text.replace(Regex("\\s+"), " ").trim()
}
