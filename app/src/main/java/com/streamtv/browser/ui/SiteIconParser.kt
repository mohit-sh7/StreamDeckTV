package com.streamtv.browser.ui

import java.net.URI

/** What a page declares about its own icons. All URLs are absolute http(s). */
data class PageIcons(
    val manifestUrl: String?,
    val appleTouch: List<String>,
    val icons: List<String>,
    val shareImage: String?
)

/** Pure parsing and ranking of a site's icon declarations. */
object SiteIconParser {

    private val TAG = Regex("<(link|meta)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("([a-zA-Z_:][-\\w:]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")

    fun parse(html: String, baseUrl: String): PageIcons {
        var manifest: String? = null
        val apple = mutableListOf<Pair<Int, String>>()
        val icons = mutableListOf<Pair<Int, String>>()
        var ogImage: String? = null
        var twitterImage: String? = null

        TAG.findAll(html).forEach { match ->
            val attrs = ATTRIBUTE.findAll(match.value).associate { m ->
                m.groupValues[1].lowercase() to
                    (m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: "")
            }
            if (match.groupValues[1].equals("meta", ignoreCase = true)) {
                val key = (attrs["property"] ?: attrs["name"])?.lowercase()
                val content = resolve(baseUrl, attrs["content"]) ?: return@forEach
                if (key == "og:image" && ogImage == null) ogImage = content
                if (key == "twitter:image" && twitterImage == null) twitterImage = content
            } else {
                val rel = attrs["rel"]?.lowercase()?.split(Regex("\\s+")) ?: return@forEach
                val href = resolve(baseUrl, attrs["href"]) ?: return@forEach
                val svg = attrs["type"]?.contains("svg") == true ||
                    href.substringBefore('?').endsWith(".svg", ignoreCase = true)
                val size = if (svg) SVG_RANK else sizeOf(attrs["sizes"])
                when {
                    "manifest" in rel -> manifest = manifest ?: href
                    rel.any { it.startsWith("apple-touch-icon") } -> apple += size to href
                    "icon" in rel -> icons += size to href
                }
            }
        }
        return PageIcons(
            manifestUrl = manifest,
            appleTouch = apple.sortedByDescending { it.first }.map { it.second },
            icons = icons.sortedByDescending { it.first }.map { it.second },
            shareImage = ogImage ?: twitterImage
        )
    }

    /** Icon URLs in the order to try them: manifest, apple-touch-icon, link icon, favicon.ico. */
    fun candidates(manifestIcons: List<String>, page: PageIcons?, pageUrl: String): List<String> =
        (manifestIcons +
            page?.appleTouch.orEmpty() +
            page?.icons.orEmpty() +
            listOfNotNull(resolve(pageUrl, "/favicon.ico"))).distinct()

    /** Largest edge in a `sizes` attribute such as "32x32 180x180"; "any" counts as scalable. */
    fun sizeOf(sizes: String?): Int {
        if (sizes == null) return 0
        if (sizes.trim().equals("any", ignoreCase = true)) return SVG_RANK
        return Regex("(\\d+)[xX]\\d+").findAll(sizes)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull() ?: 0
    }

    fun resolve(base: String, href: String?): String? {
        if (href.isNullOrBlank()) return null
        return try {
            val cleaned = href.trim().replace("&amp;", "&").replace(" ", "%20")
            var root = URI(base)
            if (root.path.isNullOrEmpty()) root = URI("$base/")
            root.resolve(cleaned).toString().takeIf {
                it.startsWith("http://") || it.startsWith("https://")
            }
        } catch (_: Exception) {
            null
        }
    }

    private const val SVG_RANK = 100_000
}
