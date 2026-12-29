package com.streamtv.browser.ui

import org.json.JSONObject
import org.json.JSONTokener

/** Pulls the readable text out of a page. Only textContent crosses over, never markup. */
object TvReader {

    data class Block(val heading: Boolean, val text: String)
    data class Article(val title: String, val blocks: List<Block>)

    val EXTRACT_JS = """
        (function(){
          var root = document.querySelector('article') || document.querySelector('main') || document.body;
          if (!root) return '';
          var out = [], total = 0;
          var nodes = root.querySelectorAll('h1,h2,h3,p,li,blockquote,pre');
          for (var i = 0; i < nodes.length && out.length < 400 && total < 60000; i++) {
            var n = nodes[i];
            if (n.closest('nav,header,footer,aside,form')) continue;
            if (n.parentElement && n.parentElement.closest('li,blockquote,p')) continue;
            var t = (n.textContent || '').replace(/\s+/g, ' ').trim();
            var heading = /^H[1-3]${'$'}/.test(n.tagName);
            if (!t || (!heading && t.length < 25)) continue;
            out.push([heading ? 1 : 0, t]);
            total += t.length;
          }
          return JSON.stringify({ title: document.title || '', blocks: out });
        })();
    """.trimIndent()

    /** [raw] is the JSON-encoded string returned by evaluateJavascript. */
    fun parse(raw: String?): Article? = try {
        val json = JSONObject(JSONTokener(raw ?: "").nextValue() as String)
        val array = json.getJSONArray("blocks")
        val blocks = (0 until array.length()).map {
            val pair = array.getJSONArray(it)
            Block(pair.getInt(0) == 1, pair.getString(1))
        }
        if (blocks.isEmpty()) null else Article(json.optString("title"), blocks)
    } catch (_: Exception) {
        null
    }
}
