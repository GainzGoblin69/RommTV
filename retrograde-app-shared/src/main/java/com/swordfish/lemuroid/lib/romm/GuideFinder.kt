package com.swordfish.lemuroid.lib.romm

/**
 * Finds a game's walkthrough on GameFAQs, and the part of it about where you are. The pages do the looking
 * themselves, with the scripts here. Used by both the Android and the Windows app.
 */
object GuideFinder {
    const val MIN_MATCH = 3.0

    private val STOP = setOf("the", "of", "a", "an", "and", "in", "to", "on")

    /** Whether a page title names the game: its words, or its name run together ("LocoRoco" in "Loco Roco"). */
    fun namesGame(
        pageTitle: String,
        game: String,
    ): Boolean {
        if (pageTitle.isBlank()) return false
        val want = words(game).filter { it !in STOP }
        if (want.isEmpty()) return true
        val have = words(pageTitle)
        val haveSet = have.toSet()
        val joined = have.joinToString("")
        if (want.joinToString("") .let { it.length >= 4 && joined.contains(it) }) return true
        return want.count { it in haveSet || (it.length >= 4 && joined.contains(it)) }.toDouble() / want.size >= 0.6
    }

    private fun words(text: String) =
        text.lowercase().replace("&", " and ").replace(Regex("[^a-z0-9]+"), " ").trim().split(" ").filter { it.isNotBlank() }

    /** Matching words count up, extra words and a different console count down. */
    fun slugScore(
        url: String,
        title: String,
        platform: String,
    ): Double {
        val m = Regex("gamefaqs\\.gamespot\\.com/([a-z0-9]+)/\\d+-([a-z0-9-]+)").find(url) ?: return 0.0
        val slugWords = m.groupValues[2].split('-').filter { it.isNotBlank() }
        val want = words(title).filter { it !in STOP }
        if (want.isNotEmpty() && slugWords.joinToString("") == want.joinToString("")) {
            return 10.0 + if (platform.isNotBlank() && m.groupValues[1] == platform) 3 else 0
        }
        val common = want.count { it in slugWords }
        if (common == 0) return 0.0
        var score = 3.0 * common - (slugWords.size - common) - (want.size - common)
        if (platform.isNotBlank() && m.groupValues[1] == platform) score += 3
        return score
    }

    fun isGuide(url: String) = Regex("gamefaqs\\.gamespot\\.com/.+/faqs/\\d+").containsMatchIn(url)

    /** Guides with several pages share one id, so a learned spot works on any of its pages. */
    fun guideId(url: String) = Regex("/faqs/(\\d+)").find(url)?.groupValues?.get(1) ?: url

    /** The first part of GameFAQs' addresses for each console ("/snes/…"). */
    fun platformSlug(systemId: String) =
        when (systemId) {
            "nes" -> "nes"
            "snes" -> "snes"
            "gb" -> "gameboy"
            "gbc" -> "gbc"
            "gba" -> "gba"
            "n64" -> "n64"
            "nds" -> "ds"
            "md", "genesis" -> "genesis"
            "scd", "segacd" -> "segacd"
            "sms" -> "sms"
            "gg" -> "gamegear"
            "psx" -> "ps"
            "psp" -> "psp"
            "dc" -> "dreamcast"
            "saturn" -> "saturn"
            "gc" -> "gamecube"
            "wii" -> "wii"
            "3ds" -> "3ds"
            "dos" -> "pc"
            "pce" -> "tg16"
            "lynx" -> "lynx"
            "atari2600" -> "2600"
            "atari7800" -> "7800"
            "ngp" -> "ngpocket"
            "ngc" -> "ngpc"
            "ws" -> "wonderswan"
            "wsc" -> "wsc"
            "fbneo", "mame2003plus" -> "arcade"
            else -> ""
        }



    private val GENERIC = setOf("zone", "stage", "level", "world", "area", "act", "round", "chapter", "mission", "floor", "dungeon")

    /**
     * Place names in RetroAchievements' description of where you are, best first. For
     * "9º stage of Kremwood Forest, 🐵:0" that's "Kremwood Forest"; for "Kulche is rollin' around in
     * Stage 1-1 [😀-9]" it's "Stage 1-1"; "Mainbrace Mayhem within Gangplank Galleon. 9 17" gives
     * "Mainbrace Mayhem" then "Gangplank Galleon".
     */
    fun locationsIn(presence: String): List<String> {
        if (presence.isBlank()) return emptyList()
        val found = LinkedHashSet<String>()

        fun add(raw: String) {
            val parts = raw.split(Regex("\\.\\s|\\s(?:within|inside|in|of|at|on|near)\\s"))
            if (parts.size > 1) parts.forEach { add(it) }
            val cleaned =
                raw.substringBefore(". ").replace(Regex("[^\\p{L}\\p{N}'’ .&-]"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim(' ', '.', '-', '\'')
                    .removePrefix("the ").removePrefix("The ")
            if (cleaned.length >= 4 && cleaned.any { it.isLetter() } && cleaned.lowercase() !in GENERIC) found += cleaned
        }
        val head = presence.split('[', '|', '•', '·').first()
        Regex("(?i)\\b(?:stage|level|world|area|zone|chapter|act|round|mission|floor|dungeon)\\s*[0-9]+(?:[-.][0-9]+)?").findAll(head).forEach { add(it.value) }
        Regex("\\b(?:in|at|of|on|inside|exploring|visiting|near|entering|through)\\s+([^,:;\\[\\(|]+)").findAll(head).forEach { add(it.groupValues[1]) }
        Regex("\\b([A-Z][\\p{L}'’]+(?:\\s+(?:of|the|de|du|[A-Z][\\p{L}'’]+))*\\s+[A-Z][\\p{L}'’]+)").findAll(head).forEach { add(it.groupValues[1]) }
        Regex("\\b([A-Z][\\p{L}'’]{4,})").findAll(head).forEach { add(it.groupValues[1]) }
        return found.toList()
    }

    /** On GameFAQs' search results: the guide list of the result whose address best matches the game. */
    const val PICK_GAME_JS = """
function(title, slug){
  function words(t){ return (t||'').toLowerCase().replace(/&/g,' and ').replace(/[^a-z0-9]+/g,' ').trim().split(' ').filter(function(w){ return w; }); }
  var STOP = {the:1, of:1, a:1, an:1, and:1, 'in':1, to:1, on:1};
  var want = words(title).filter(function(w){ return !STOP[w]; });
  var best = null, bestScore = 2.5, seen = {};
  Array.prototype.slice.call(document.querySelectorAll('a[href]')).forEach(function(a){
    var m = (a.getAttribute('href') || '').match(/^(?:https?:\/\/gamefaqs\.gamespot\.com)?\/([a-z0-9]+)\/([0-9]+)-([a-z0-9-]+)/);
    if (!m) return;
    var base = '/' + m[1] + '/' + m[2] + '-' + m[3];
    if (seen[base]) return; seen[base] = 1;
    var sw = m[3].split('-').filter(function(w){ return w; });
    var common = want.filter(function(w){ return sw.indexOf(w) >= 0; }).length;
    var score;
    if (want.length && sw.join('') === want.join('')) score = 10;
    else if (!common) return;
    else score = 3 * common - (sw.length - common) - (want.length - common);
    if (slug && m[1] === slug) score += 3;
    if (score > bestScore) { bestScore = score; best = base; }
  });
  return best ? 'https://gamefaqs.gamespot.com' + best + '/faqs' : '';
}
"""

    /** On a game's guide list: its top full walkthrough (only this game's guides count). */
    const val PICK_GUIDE_JS = """
function(){
  var here = location.pathname.replace(/\/faqs\/?$/, '');
  var links = Array.prototype.slice.call(document.querySelectorAll('a[href]')).filter(function(a){
    var h = a.getAttribute('href') || '';
    return h.indexOf(here + '/faqs/') >= 0 && /\/faqs\/[0-9]+/.test(h);
  });
  if (!links.length) return '';
  var walk = links.filter(function(a){ return /walkthrough/i.test(a.textContent || ''); });
  var faq = links.filter(function(a){ return /faq|guide/i.test(a.textContent || ''); });
  return (walk[0] || faq[0] || links[0]).href;
}
"""

    const val LOCATE_JS = """
function(cands){
  function norm(t){
    return (t||'').toLowerCase()
      .replace(/[‐-―−]/g,'-')
      .replace(/(\d)\s*-\s*(\d)/g,'$1x$2')
      .replace(/[^a-z0-9À-ɏ ]+/g,' ')
      .replace(/\s+/g,' ').trim();
  }
  var STOP = {the:1,of:1,in:1,at:1,a:1,an:1,and:1,to:1,on:1,is:1,'for':1,with:1,from:1};
  function toks(t){ return norm(t).split(' ').filter(function(w){ return w && !STOP[w]; }); }
  var root = document.querySelector('#faqwrap') || document.querySelector('#faqtext') || document.body;
  var lines = [];
  var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
  var n, pos = 0;
  while ((n = walker.nextNode())) {
    var p = n.parentElement;
    if (!p || (p.offsetParent === null && p !== document.body)) continue;
    var text = n.nodeValue, start = 0;
    var parts = text.split('\n');
    for (var i = 0; i < parts.length; i++) {
      var raw = parts[i];
      if (raw.trim().length) lines.push({node:n, offset:start, text:raw.trim(), pos:pos + start, tag:p.tagName});
      start += raw.length + 1;
    }
    pos += text.length;
  }
  if (!lines.length) return JSON.stringify({how:'none'});
  var total = pos || 1;
  var docNorm = lines.map(function(l){ return norm(l.text); }).join(' | ');
  function count(w){ var c = 0, i = 0; while ((i = docNorm.indexOf(w, i)) >= 0 && c < 60) { c++; i += w.length; } return c; }
  function isRule(t){ return /^[=\-*_#~+]{4,}\s*$/.test(t); }
  var heads = [];
  for (var k = 0; k < lines.length; k++) {
    var l = lines[k], t = l.text;
    if (t.length < 3 || t.length > 90 || isRule(t)) continue;
    var letters = t.replace(/[^A-Za-z]/g,''), upper = t.replace(/[^A-Z]/g,'');
    var h = /^H[1-6]$/.test(l.tag) ||
      (letters.length >= 3 && upper.length / letters.length >= 0.7) ||
      (t.length <= 60 && k + 1 < lines.length && isRule(lines[k+1].text)) ||
      /^\s*(\[?[a-z]{0,3}\d+[\.\)\]:]|[ivx]+\.|(chapter|stage|level|world|area|zone|part|act|mission|walkthrough)\b)/i.test(t);
    if (h) heads.push({line:l, idx:k, toks:toks(t), n:norm(t)});
  }
  var weights = {};
  function weight(w){
    if (weights[w] === undefined) {
      var c = count(w);
      weights[w] = c === 0 ? 0 : (/^[0-9x]+$/.test(w) ? 0.6 : 1) * (1 / (1 + c / 8));
    }
    return weights[w];
  }
  var best = null;
  for (var hi = 0; hi < heads.length; hi++) {
    var hd = heads[hi], score = 0;
    for (var ci = 0; ci < cands.length; ci++) {
      var ct = toks(cands[ci]), cp = norm(cands[ci]), s = 0, hits = 0;
      for (var ti = 0; ti < ct.length; ti++) if (hd.toks.indexOf(ct[ti]) >= 0) { s += weight(ct[ti]); hits++; }
      if (ct.length && hits === ct.length) s += 1.5;
      if (cp.length >= 4 && hd.n.indexOf(cp) >= 0) s += 2;
      s *= (ci === 0 ? 1 : 0.8);
      if (s > score) score = s;
    }
    if (score <= 0) continue;
    // A line in a list of headings (the table of contents) loses a tie to the heading of the section itself
    hd.score = score;
    hd.inList = (hi > 0 && heads[hi - 1].idx === hd.idx - 1) || (hi + 1 < heads.length && heads[hi + 1].idx === hd.idx + 1);
    if (!best || score > best.score + 0.01 || (Math.abs(score - best.score) <= 0.01 && best.inList && !hd.inList)) best = hd;
  }
  function go(line, how, label){
    var r = document.createRange();
    r.setStart(line.node, Math.min(line.offset, line.node.length));
    r.setEnd(line.node, Math.min(line.offset + 1, line.node.length));
    var rect = r.getBoundingClientRect();
    window.scrollTo(0, Math.max(0, rect.top + window.scrollY - 70));
    var mark = document.createElement('div');
    mark.style.cssText = 'position:absolute;left:0;width:6px;height:' + Math.max(24, rect.height * 3) + 'px;background:#8fdc4e;z-index:99999;transition:opacity 1.5s';
    mark.style.top = (rect.top + window.scrollY - 4) + 'px';
    document.body.appendChild(mark);
    setTimeout(function(){ mark.style.opacity = '0'; }, 2500);
    setTimeout(function(){ mark.remove(); }, 4200);
    return JSON.stringify({how:how, label:label});
  }
  if (best && best.score >= 1.5) return go(best.line, 'section', best.line.text);
  function find(p){
    var hits = [];
    for (var k = 0; k < lines.length && hits.length < 3; k++) if (norm(lines[k].text).indexOf(p) >= 0) hits.push(lines[k]);
    if (!hits.length) return null;
    return (hits.length > 1 && hits[0].pos < total * 0.15) ? hits[1] : hits[0];
  }
  for (var c2 = 0; c2 < cands.length; c2++) {
    var p2 = norm(cands[c2]);
    if (p2.length < 4) continue;
    var f = find(p2);
    if (f) return go(f, 'phrase', cands[c2]);
  }
  var words = [];
  cands.forEach(function(c){ toks(c).forEach(function(w){ if (w.length >= 5 && /[a-z]/.test(w) && count(w) > 0) words.push(w); }); });
  words.sort(function(a, b){ return count(a) - count(b); });
  if (words.length) { var f2 = find(words[0]); if (f2) return go(f2, 'word', words[0]); }
  return JSON.stringify({how:'none'});
}
"""

    const val READER_JS = """
(function(){
  var css = 'html,body{background:transparent!important;color:#e6edf3!important}' +
    'a{color:#8fdc4e!important}' +
    'pre,#faqtext,#faqwrap,.ffaq{color:#e6edf3!important;background:transparent!important;white-space:pre-wrap!important;font-size:15px!important;line-height:1.45!important}' +
    'img{max-width:100%!important;height:auto!important}' +
    'div,section,main,article,header,nav,table,td,th,tr,ul,li,p,span{background-color:transparent!important;background-image:none!important}' +
    '[id*="ad_"],[class*="ad_"],[class*="adsby"],iframe{display:none!important}';
  css += 'html,body{max-width:100%!important;overflow-x:hidden!important}' +
    '#faqwrap,#faqtext,.ffaq,pre{max-width:100%!important;width:auto!important;min-width:0!important;box-sizing:border-box!important}' +
    'pre,#faqtext,#faqwrap,.ffaq{white-space:pre-wrap!important;overflow-wrap:anywhere!important;word-break:break-word!important;overflow-x:hidden!important}' +
    '*:focus,*:focus-visible{outline:none!important;box-shadow:none!important}' +
    '*{-webkit-tap-highlight-color:transparent!important}';
  var s = document.createElement('style'); s.textContent = css; document.head.appendChild(s);
  // GameFAQs' floating buttons (like its "back to top") — the menu has its own
  function hideFloating(){
    Array.prototype.slice.call(document.querySelectorAll('body *')).forEach(function(el){
      var p = getComputedStyle(el).position;
      if (p === 'fixed' || p === 'sticky') el.style.display = 'none';
    });
  }
  hideFloating();
  function fitColumns(){
    var pres = document.querySelectorAll('pre');
    if (!pres.length) return;
    var width = (document.documentElement.clientWidth || window.innerWidth) - 24;
    var size = Math.max(9, Math.min(15, Math.floor(width / (80 * 0.61))));
    for (var i = 0; i < pres.length; i++) { pres[i].style.setProperty('font-size', size + 'px', 'important'); }
  }
  fitColumns();
  window.addEventListener('resize', fitColumns);
  // Some only appear after scrolling
  var pending = false;
  window.addEventListener('scroll', function(){
    if (pending) return; pending = true;
    setTimeout(function(){ pending = false; hideFloating(); }, 400);
  });
  var guide = document.querySelector('#faqwrap') || document.querySelector('#faqtext');
  if (!guide) return;
  var node = guide;
  while (node && node.parentElement && node !== document.body) {
    var parent = node.parentElement;
    for (var i = 0; i < parent.children.length; i++) {
      var c = parent.children[i];
      if (c === node) continue;
      if (c.querySelector && (c.querySelector('a[href*="?page="]') || c.querySelector('.paginate') || c.className.indexOf('paginate') >= 0)) continue;
      if (c.tagName === 'SCRIPT' || c.tagName === 'STYLE') continue;
      c.style.display = 'none';
    }
    parent.style.background = 'transparent'; parent.style.margin = '0'; parent.style.padding = '8px';
    node = parent;
  }
})();
"""
}
