/* StreamDeckTV Page Reader - extracts structured JSON for native TV Mode.
 * Output is treated as untrusted by Kotlin. Never auto-accepts cookie/consent banners.
 */
(function (recipe) {
  function textOf(el) {
    return el ? (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim() : '';
  }

  function imgSrc(el) {
    if (!el) return '';
    var img = el.tagName === 'IMG' ? el : el.querySelector('img');
    if (!img) return '';
    return img.currentSrc || img.src || img.getAttribute('data-src') || '';
  }

  function hasFormsOrCheckout() {
    var path = (location.pathname || '').toLowerCase();
    if (/\/(login|signin|sign-in|signup|checkout|payment|billing|cart|auth|oauth)\b/.test(path)) {
      return true;
    }
    var pw = document.querySelector('input[type="password"]');
    var card = document.querySelector('input[autocomplete*="cc-"], input[name*="card" i]');
    return !!(pw || card);
  }

  function readJsonLdType() {
    var scripts = document.querySelectorAll('script[type="application/ld+json"]');
    for (var i = 0; i < scripts.length; i++) {
      try {
        var data = JSON.parse(scripts[i].textContent || '{}');
        var t = (data['@type'] || '').toString().toLowerCase();
        if (t) return t;
      } catch (e) {}
    }
    return '';
  }

  function readOg(prop) {
    var m = document.querySelector('meta[property="og:' + prop + '"], meta[name="og:' + prop + '"]');
    return m ? (m.getAttribute('content') || '').trim() : '';
  }

  function extractFromRecipe(r) {
    if (!r || !r.rowsSelector || !r.cardSelector) return [];
    var rows = [];
    document.querySelectorAll(r.rowsSelector).forEach(function (rowEl, rIdx) {
      var heading = r.titleSelector ? textOf(rowEl.querySelector(r.titleSelector)) : '';
      var cards = [];
      rowEl.querySelectorAll(r.cardSelector).forEach(function (cardEl, cIdx) {
        var link = cardEl.tagName === 'A' ? cardEl : cardEl.querySelector('a');
        var title = r.cardTitleSelector ? textOf(cardEl.querySelector(r.cardTitleSelector)) : (cardEl.getAttribute('aria-label') || textOf(cardEl));
        var img = r.imageSelector ? imgSrc(cardEl.querySelector(r.imageSelector)) : imgSrc(cardEl);
        if (!title && !img) return;
        var sdtvId = 'sdtv_' + rIdx + '_' + cIdx;
        cardEl.setAttribute('data-sdtv-card-id', sdtvId);
        cards.push({
          id: sdtvId,
          title: title.slice(0, 120),
          image: img,
          href: link ? link.href : ''
        });
      });
      if (cards.length > 0) {
        rows.push({ title: heading || ('Row ' + (rIdx + 1)), cards: cards });
      }
    });
    return rows;
  }

  function extractGenericRows() {
    var rows = [];
    var sections = document.querySelectorAll('section, [role="region"], [class*="tray" i], [class*="carousel" i], [class*="shelf" i]');
    sections.forEach(function (sec, rIdx) {
      if (rows.length >= 12) return;
      var heading = textOf(sec.querySelector('h1, h2, h3, [class*="title" i]'));
      var cards = [];
      var anchors = sec.querySelectorAll('a[href], [role="listitem"], [role="button"]');
      anchors.forEach(function (el, cIdx) {
        if (cards.length >= 24) return;
        var img = imgSrc(el);
        var title = (el.getAttribute('aria-label') || textOf(el)).slice(0, 120);
        if (!img && !title) return;
        if (el.getBoundingClientRect().width < 60) return;
        var sdtvId = 'sdtv_g_' + rIdx + '_' + cIdx;
        el.setAttribute('data-sdtv-card-id', sdtvId);
        cards.push({ id: sdtvId, title: title, image: img, href: el.href || '' });
      });
      if (cards.length >= 2) {
        rows.push({ title: heading || ('Section ' + (rIdx + 1)), cards: cards });
      }
    });
    return rows;
  }

  function extractEpisodes() {
    var eps = [];
    document.querySelectorAll('a[href*="episode" i], [class*="episode" i]').forEach(function (el, idx) {
      if (eps.length >= 60) return;
      var t = textOf(el).slice(0, 100);
      if (!t) return;
      var sdtvId = 'sdtv_ep_' + idx;
      el.setAttribute('data-sdtv-card-id', sdtvId);
      eps.push({ id: sdtvId, number: idx + 1, title: t, season: '', tag: '' });
    });
    return eps;
  }

  function extractArticleBlocks() {
    var root = document.querySelector('article') || document.querySelector('main') || document.body;
    var blocks = [];
    if (!root) return blocks;
    root.querySelectorAll('h1, h2, h3, p, blockquote, li').forEach(function (el) {
      if (blocks.length >= 120) return;
      var txt = textOf(el);
      if (txt.length < 3) return;
      blocks.push({ kind: el.tagName.toLowerCase(), text: txt });
    });
    return blocks;
  }

  function extractNavLinks(selector) {
    var out = [];
    document.querySelectorAll(selector).forEach(function (a) {
      if (out.length >= 20) return;
      var t = textOf(a).slice(0, 60);
      if (t && a.href) out.push({ title: t, href: a.href });
    });
    return out;
  }

  var usedRecipe = false;
  var rows = extractFromRecipe(recipe);
  if (rows.length > 0) {
    usedRecipe = true;
  } else {
    rows = extractGenericRows();
  }

  var cardCount = rows.reduce(function (sum, r) { return sum + r.cards.length; }, 0);
  var articleEl = document.querySelector('article');
  var paragraphChars = 0;
  document.querySelectorAll('p').forEach(function (p) { paragraphChars += textOf(p).length; });
  var hasLargeVideo = false;
  document.querySelectorAll('video').forEach(function (v) {
    var r = v.getBoundingClientRect();
    if (r.width >= 300 && r.height >= 168) hasLargeVideo = true;
  });

  // Throttled MutationObserver for dynamic infinite scroll / SPA route changes
  if (!window.__sdtvReaderObserver && typeof MutationObserver !== 'undefined') {
    var t = null;
    window.__sdtvReaderObserver = new MutationObserver(function () {
      if (t) return;
      t = setTimeout(function () {
        t = null;
        window.__sdtvReaderDirty = true;
      }, 900);
    });
    window.__sdtvReaderObserver.observe(document.documentElement, { childList: true, subtree: true });
  }

  return JSON.stringify({
    url: location.href,
    title: readOg('title') || document.title || '',
    ogType: readOg('type'),
    ogImage: readOg('image'),
    jsonLdType: readJsonLdType(),
    hasFormOrPayment: hasFormsOrCheckout(),
    hasArticleTag: !!articleEl,
    paragraphChars: paragraphChars,
    hasLargeVideo: hasLargeVideo,
    usedRecipe: usedRecipe,
    cardCount: cardCount,
    rows: rows,
    episodes: extractEpisodes(),
    articleBlocks: extractArticleBlocks(),
    sidebarLinks: extractNavLinks('aside a[href], nav a[href]'),
    footerLinks: extractNavLinks('footer a[href]')
  });
})(window.__sdtvActiveRecipe || null);
