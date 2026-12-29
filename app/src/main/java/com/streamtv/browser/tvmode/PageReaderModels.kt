package com.streamtv.browser.tvmode

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin models, classifier, and recipe parser for Native TV Mode (Part D).
 * All JSON coming from page_reader.js is treated as untrusted.
 */
object PageReaderModels {

    enum class PageType {
        GRID,
        ARTICLE,
        VIDEO,
        OTHER
    }

    enum class ComfortFilter(val label: String) {
        NORMAL("Normal"),
        NIGHT_DIM("Night Dim"),
        WARM_NIGHT("Warm Night"),
        HIGH_CONTRAST("High Contrast")
    }

    data class CardItem(
        val id: String,
        val title: String,
        val imageUrl: String,
        val href: String
    )

    data class RowSection(
        val title: String,
        val cards: List<CardItem>
    )

    data class EpisodeItem(
        val id: String,
        val number: Int,
        val title: String,
        val season: String,
        val tag: String
    )

    data class ArticleBlock(
        val kind: String,
        val text: String
    )

    data class NavLink(
        val title: String,
        val href: String
    )

    data class SiteRecipe(
        val host: String,
        val rowsSelector: String,
        val titleSelector: String,
        val cardSelector: String,
        val cardTitleSelector: String,
        val imageSelector: String
    ) {
        fun toJsObject(): String {
            return JSONObject().apply {
                put("host", host)
                put("rowsSelector", rowsSelector)
                put("titleSelector", titleSelector)
                put("cardSelector", cardSelector)
                put("cardTitleSelector", cardTitleSelector)
                put("imageSelector", imageSelector)
            }.toString()
        }
    }

    data class PageSnapshot(
        val url: String,
        val title: String,
        val ogType: String,
        val ogImage: String,
        val jsonLdType: String,
        val hasFormOrPayment: Boolean,
        val hasArticleTag: Boolean,
        val paragraphChars: Int,
        val hasLargeVideo: Boolean,
        val usedRecipe: Boolean,
        val cardCount: Int,
        val rows: List<RowSection>,
        val episodes: List<EpisodeItem>,
        val articleBlocks: List<ArticleBlock>,
        val sidebarLinks: List<NavLink>,
        val footerLinks: List<NavLink>
    )

    const val MIN_GRID_CARDS = 6

    /**
     * Classifies a page as grid, article, video, or other using DOM, JSON-LD, and Open Graph.
     * - Login, payment, and form pages stay in Original view (classified as OTHER with fallback).
     * - Grids with fewer than 6 cards fall back to Original view.
     */
    fun classifyPage(snapshot: PageSnapshot): PageType {
        if (snapshot.hasFormOrPayment) return PageType.OTHER

        val ld = snapshot.jsonLdType.lowercase()
        val og = snapshot.ogType.lowercase()

        if (snapshot.hasLargeVideo || ld.contains("videoobject") || og.startsWith("video")) {
            return PageType.VIDEO
        }
        if (snapshot.cardCount >= MIN_GRID_CARDS && snapshot.rows.isNotEmpty()) {
            return PageType.GRID
        }
        if (snapshot.hasArticleTag ||
            snapshot.paragraphChars >= 600 ||
            ld.contains("article") ||
            ld.contains("newsarticle") ||
            og == "article"
        ) {
            return PageType.ARTICLE
        }
        return PageType.OTHER
    }

    /**
     * Returns true when TV Mode should automatically fall back to Original view.
     */
    fun shouldStayInOriginalView(snapshot: PageSnapshot, classified: PageType): Boolean {
        if (snapshot.hasFormOrPayment) return true
        return when (classified) {
            PageType.GRID -> snapshot.cardCount < MIN_GRID_CARDS
            PageType.ARTICLE -> snapshot.articleBlocks.isEmpty()
            PageType.VIDEO -> !snapshot.hasLargeVideo
            PageType.OTHER -> snapshot.cardCount < MIN_GRID_CARDS && snapshot.articleBlocks.isEmpty()
        }
    }

    fun parseRecipe(jsonText: String): SiteRecipe? {
        return try {
            val o = JSONObject(jsonText)
            val host = o.optString("host").trim()
            val rowsSel = o.optString("rowsSelector").trim()
            val cardSel = o.optString("cardSelector").trim()
            if (host.isEmpty() || rowsSel.isEmpty() || cardSel.isEmpty()) return null
            SiteRecipe(
                host = host,
                rowsSelector = rowsSel,
                titleSelector = o.optString("titleSelector"),
                cardSelector = cardSel,
                cardTitleSelector = o.optString("cardTitleSelector"),
                imageSelector = o.optString("imageSelector")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun parseUntrustedSnapshot(rawJsResult: String?): PageSnapshot? {
        if (rawJsResult.isNullOrBlank() || rawJsResult == "null") return null
        val jsonStr = try {
            org.json.JSONTokener(rawJsResult).nextValue()?.toString() ?: return null
        } catch (_: Exception) {
            return null
        }
        return try {
            val o = JSONObject(jsonStr)
            val rows = parseRows(o.optJSONArray("rows"))
            val episodes = parseEpisodes(o.optJSONArray("episodes"))
            val blocks = parseBlocks(o.optJSONArray("articleBlocks"))
            val sideLinks = parseLinks(o.optJSONArray("sidebarLinks"))
            val footLinks = parseLinks(o.optJSONArray("footerLinks"))
            PageSnapshot(
                url = o.optString("url"),
                title = o.optString("title").take(200),
                ogType = o.optString("ogType"),
                ogImage = o.optString("ogImage"),
                jsonLdType = o.optString("jsonLdType"),
                hasFormOrPayment = o.optBoolean("hasFormOrPayment", false),
                hasArticleTag = o.optBoolean("hasArticleTag", false),
                paragraphChars = o.optInt("paragraphChars", 0),
                hasLargeVideo = o.optBoolean("hasLargeVideo", false),
                usedRecipe = o.optBoolean("usedRecipe", false),
                cardCount = o.optInt("cardCount", rows.sumOf { it.cards.size }),
                rows = rows,
                episodes = episodes,
                articleBlocks = blocks,
                sidebarLinks = sideLinks,
                footerLinks = footLinks
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRows(arr: JSONArray?): List<RowSection> {
        if (arr == null) return emptyList()
        val out = mutableListOf<RowSection>()
        for (i in 0 until arr.length().coerceAtMost(20)) {
            val ro = arr.optJSONObject(i) ?: continue
            val cardsArr = ro.optJSONArray("cards") ?: continue
            val cards = mutableListOf<CardItem>()
            for (j in 0 until cardsArr.length().coerceAtMost(40)) {
                val co = cardsArr.optJSONObject(j) ?: continue
                val id = co.optString("id")
                val title = co.optString("title").take(140)
                if (id.isBlank() || title.isBlank()) continue
                cards.add(CardItem(id, title, co.optString("image"), co.optString("href")))
            }
            if (cards.isNotEmpty()) {
                out.add(RowSection(ro.optString("title", "Row ${i + 1}").take(80), cards))
            }
        }
        return out
    }

    private fun parseEpisodes(arr: JSONArray?): List<EpisodeItem> {
        if (arr == null) return emptyList()
        val out = mutableListOf<EpisodeItem>()
        for (i in 0 until arr.length().coerceAtMost(80)) {
            val eo = arr.optJSONObject(i) ?: continue
            out.add(
                EpisodeItem(
                    id = eo.optString("id"),
                    number = eo.optInt("number", i + 1),
                    title = eo.optString("title").take(100),
                    season = eo.optString("season"),
                    tag = eo.optString("tag")
                )
            )
        }
        return out
    }

    private fun parseBlocks(arr: JSONArray?): List<ArticleBlock> {
        if (arr == null) return emptyList()
        val out = mutableListOf<ArticleBlock>()
        for (i in 0 until arr.length().coerceAtMost(150)) {
            val bo = arr.optJSONObject(i) ?: continue
            val txt = bo.optString("text")
            if (txt.isBlank()) continue
            out.add(ArticleBlock(bo.optString("kind", "p"), txt))
        }
        return out
    }

    private fun parseLinks(arr: JSONArray?): List<NavLink> {
        if (arr == null) return emptyList()
        val out = mutableListOf<NavLink>()
        for (i in 0 until arr.length().coerceAtMost(25)) {
            val lo = arr.optJSONObject(i) ?: continue
            val t = lo.optString("title")
            val h = lo.optString("href")
            if (t.isNotBlank() && h.isNotBlank()) out.add(NavLink(t, h))
        }
        return out
    }
}
