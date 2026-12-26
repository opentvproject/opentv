/*
  This file is part of OpenTV.
  Copyright (C) 2026 The OpenTV Contributors
  Licensed under the GNU General Public License v3.0 or later.

  The little the website does by itself: the newest version's number, the copy button, and the guide on the
  first page. Everything on the site works without it. Plain old JavaScript, for the browsers on older TV boxes.
  Its words are in the pages (data-done, data-open …), so that they get translated with them.
*/
(function () {
  "use strict";
  var OWNER = "opentvproject", REPO = "opentv";
  var each = function (list, f) { Array.prototype.forEach.call(list, f); };
  var all = function (what) { return document.querySelectorAll(what); };
  var page = document.documentElement, root = page.getAttribute("data-root") || "./", mirrored = page.dir === "rtl";
  // Persian has digits of its own.
  var digits = function (n) { return page.lang === "fa" ? String(n).replace(/\d/g, function (d) { return "۰۱۲۳۴۵۶۷۸۹".charAt(d); }) : String(n); };
  var put = function (text) { for (var i = 1; i < arguments.length; i++) text = text.replace("%" + i, arguments[i]); return text; };

  // ---- Whose site is this? ------------------------------------------------------------------
  // On somebody.github.io/project the address says which GitHub project the page belongs to, so
  // a fork's copy offers the fork's own releases. Anywhere else it is OpenTV itself.
  var fork = (function () {
    var host = /^([^.]+)\.github\.io$/i.exec(location.hostname);
    var first = location.pathname.split("/").filter(Boolean)[0];
    return host && first && !/\.html$/.test(first) ? { owner: host[1], repo: first } : null;
  })();
  var project = fork || { owner: OWNER, repo: REPO };
  var ours = "https://github.com/" + OWNER + "/" + REPO, theirs = "https://github.com/" + project.owner + "/" + project.repo;
  if (theirs.toLowerCase() !== ours) {
    each(all('a[href^="' + ours + '"]'), function (a) { a.href = theirs + a.getAttribute("href").slice(ours.length); });
    // The downloads and stars on the first page are OpenTV's, not theirs.
    each(all(".nums"), function (e) { e.hidden = true; });
  }

  // ---- The short address for the TV ---------------------------------------------------------
  // What the page says is right for OpenTV's own site; on another address it is this one's.
  if (/^https?:$/.test(location.protocol) && !/^(localhost|127\.|\[)/.test(location.hostname)) {
    var link = document.createElement("a");
    link.href = root;
    each(all("[data-short]"), function (e) { var short = link.host + link.pathname + "apk"; if (e.textContent !== short) e.textContent = short; });
  }
  each(all("[data-copy]"), function (button) {
    button.hidden = false;
    button.addEventListener("click", function () {
      var text = document.querySelector(button.getAttribute("data-copy")).textContent, before = button.textContent;
      var say = function (word) { button.textContent = word; setTimeout(function () { button.textContent = before; }, 1800); };
      var byHand = function () {
        var box = document.createElement("textarea"), ok = false;
        box.value = text; box.style.position = "fixed"; box.style.opacity = "0";
        document.body.appendChild(box); box.select();
        try { ok = document.execCommand("copy"); } catch (e) { /* said below */ }
        document.body.removeChild(box); button.focus();
        say(button.getAttribute(ok ? "data-done" : "data-failed"));
      };
      if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(text).then(function () { say(button.getAttribute("data-done")); }, byHand);
      else byHand();
    });
  });

  // ---- A menu that is too long for a phone shows the page you are on --------------------------
  var here = document.querySelector(".top nav [aria-current]");
  if (here) {
    var bar = here.parentNode, item = here.getBoundingClientRect(), edge = bar.getBoundingClientRect();
    if (item.left < edge.left || item.right > edge.right) bar.scrollLeft += (item.left + item.right - edge.left - edge.right) / 2;
  }

  // ---- The other languages --------------------------------------------------------------------
  // The menu leads to the same place on the page. And who comes from elsewhere and whose browser asks for another
  // language that is there gets a line that says so, nothing more.
  var menu = document.querySelector(".langs details"), tongues = all(".langs a");
  each(tongues, function (a) { a.addEventListener("click", function () { if (location.hash.length > 1) a.hash = location.hash; }); });
  if (menu) {
    document.addEventListener("click", function (e) { if (menu.open && !menu.contains(e.target)) menu.open = false; });
    menu.addEventListener("keydown", function (e) { if (e.key === "Escape" && menu.open) { menu.open = false; menu.querySelector("summary").focus(); } });
  }
  (function () {
    var from = document.createElement("a"), wants = navigator.languages || [navigator.language || ""], found = null;
    from.href = document.referrer || "about:blank";
    if (!tongues.length || (document.referrer && from.host === location.host)) return;
    var fits = function (want, a) {   // de-AT is happy with de, zh-CN with zh-Hans, and pt-PT with pt but not with pt-BR
      var tag = a.getAttribute("hreflang").toLowerCase(), w = want.toLowerCase().replace(/^no\b/, "nb").replace(/^in\b/, "id");
      return w === tag || (w.split("-")[0] === tag.split("-")[0] && (tag.indexOf("-") < 0 || tag === "zh-hans"));
    };
    for (var i = 0; i < wants.length && !found; i++) {
      for (var exact = 1; exact >= 0 && !found; exact--) each(tongues, function (a) {
        if (!found && (exact ? a.getAttribute("hreflang").toLowerCase() === wants[i].toLowerCase() : fits(wants[i], a))) found = a;
      });
    }
    if (!found || found.getAttribute("aria-current") || !found.getAttribute("data-hint")) return;
    var line = document.createElement("p"), link = document.createElement("a");
    line.className = "also-in"; link.href = found.getAttribute("href") + location.hash; link.textContent = found.getAttribute("data-hint");
    line.lang = link.lang = found.lang; line.dir = /^(ar|fa)$/.test(found.lang) ? "rtl" : "ltr";
    line.appendChild(link);
    var header = document.querySelector("header.top");
    header.parentNode.insertBefore(line, header);
  })();

  // ---- One device at a time on the install page ----------------------------------------------
  // Without this script all of them are there, one below the other.
  var tabs = document.querySelector("[data-tabs]");
  if (tabs) {
    var links = tabs.querySelectorAll("a"), ids = Array.prototype.map.call(links, function (a) { return a.getAttribute("href").slice(1); });
    var open = function (id) {
      each(links, function (a) { if (a.getAttribute("href") === "#" + id) a.setAttribute("aria-current", "true"); else a.removeAttribute("aria-current"); });
      ids.forEach(function (i) { document.getElementById(i).hidden = i !== id; });
    };
    var ua = navigator.userAgent, wanted = function () { var i = location.hash.slice(1); return ids.indexOf(i) >= 0 ? i : null; };
    open(wanted() || (/\bAFT[A-Z0-9]/.test(ua) ? "fire-tv" : /Android/.test(ua) && /Mobile/.test(ua) ? "phone" : ids[0]));
    if (wanted()) document.getElementById(wanted()).scrollIntoView();
    window.addEventListener("hashchange", function () { if (wanted()) open(wanted()); });
    each(links, function (a) {
      a.addEventListener("click", function (e) {
        e.preventDefault(); open(a.getAttribute("href").slice(1));
        try { history.replaceState(null, "", a.getAttribute("href")); } catch (x) { /* opened from a file */ }
      });
    });
  }

  // ---- The newest version, asked from GitHub once per visit ---------------------------------
  var places = all("[data-version]");
  if (places.length && window.fetch) {
    var show = function (r) {
      if (!r || !r.v || !r.d || !r.s) return;
      var date = new Date(r.d).toLocaleDateString(page.lang === "en" ? "en-GB" : page.lang + (page.lang === "ar" ? "-u-nu-latn" : ""), { day: "numeric", month: "long", year: "numeric" });
      each(places, function (p) { p.textContent = put(p.getAttribute("data-version"), r.v, date, digits(Math.round(r.s / 1048576))); });
    };
    var key = "newest:" + project.owner + "/" + project.repo, kept = null;
    try { kept = JSON.parse(sessionStorage.getItem(key)); } catch (e) { /* asked again */ }
    if (kept) show(kept);
    else fetch("https://api.github.com/repos/" + project.owner + "/" + project.repo + "/releases/latest", { headers: { Accept: "application/vnd.github+json" } })
      .then(function (a) { return a.ok ? a.json() : null; })
      .then(function (release) {
        if (!release) return;
        var apk = (release.assets || []).filter(function (f) { return /\.apk$/i.test(f.name); })[0];
        var r = { v: String(release.tag_name || "").replace(/^v/, ""), d: release.published_at, s: apk && apk.size };
        try { sessionStorage.setItem(key, JSON.stringify(r)); } catch (e) { /* then it is asked again */ }
        show(r);
      })
      .catch(function () { /* the line on the page is right without it */ });
  }

  // ---- A link to one of the questions opens it ------------------------------------------------
  var answer = function () { var e = location.hash.length > 1 && document.getElementById(location.hash.slice(1)); if (e && e.tagName === "DETAILS") { e.open = true; e.scrollIntoView(); } };
  answer(); window.addEventListener("hashchange", answer);

  // ---- Every setting: the search box, and links that open an entry ---------------------------
  // Without this script the entries are there all the same, and the browser's own search finds them.
  var finder = document.querySelector("[data-find]");
  if (finder) {
    var box = finder.querySelector("input"), count = finder.querySelector("output"), toggle = finder.querySelector("button"), none = document.querySelector(".none"), chips = document.querySelector(".parts"), head = document.querySelector(".head");
    // Accents, Arabic vowel signs, Hindi dots and letters that only look different don't matter: "senal" finds "señal".
    var same = { "ß": "ss", "ø": "o", "æ": "ae", "ł": "l", "đ": "d", "ı": "i", "ς": "σ", "ي": "ی", "ى": "ی", "ك": "ک", "ة": "ه", "ँ": "ं" };
    var german = document.documentElement.lang === "de";
    var plain = function (t) {
      t = t.replace(/…/g, " ").toLowerCase().replace(/[’'\u02bc\u00ad\u0640\u200c-\u200f]/g, "").replace(/[٠-٩۰-۹]/g, function (d) { return d.charCodeAt(0) & 15; });
      if (t.normalize) t = t.normalize("NFKD").replace(/[\u0300-\u036f\u064b-\u065f\u093c]/g, "");
      t = t.replace(/[ßøæłđıςيىكةँ]/g, function (c) { return same[c]; });
      return german ? t.replace(/([aou])e/g, "$1") : t;   // "loeschen" is "löschen"
    };
    var split = function (t) { return plain(t).split(/[\s,;:!?"“”„«»()\/\\、。，؛،؟…]+/).filter(Boolean); };
    var sets = Array.prototype.map.call(all(".set"), function (e) {
      var more = " " + (e.getAttribute("data-w") || ""), copy = e.cloneNode(true);
      each(copy.querySelectorAll("dt, .here"), function (t) { t.parentNode.removeChild(t); });   // "When it helps" stands in half of them
      var name = Array.prototype.map.call(copy.querySelector("summary").childNodes, function (n) { return n.textContent; }).join(" ");
      return { el: e, raw: copy.textContent, own: " " + split(name + more).join(" ") + " ", text: plain(copy.textContent + more) };
    });
    var parts = Array.prototype.map.call(all("[data-part]"), function (e) { return { el: e, sets: e.querySelectorAll(".set") }; });
    var solid = /^[\u0e00-\u0e7f\u3040-\u30ff\u4e00-\u9fff]+$/;   // Thai, Japanese and Chinese are written without spaces
    var capital = function (s, w) { return /^[a-z0-9]{2,3}$/.test(w) && new RegExp("(^|[^A-Z0-9])" + w.toUpperCase() + "(?![A-Z0-9])").test(s.raw); };   // PIN, and PIN’i
    var find = function (words, short) {
      return sets.filter(function (s) {
        return words.every(function (w) {
          var alone = solid.test(w) ? w : w.length > 1 && " " + w + " ";
          return short && alone && w.length < 4 && w !== "tv" ? s.own.indexOf(alone) >= 0 || capital(s, w) : s.text.indexOf(w) >= 0;
        });
      });
    };
    // The entries that most of the words lead to. A rare word counts more than one that is everywhere, and one from the
    // name or the hidden words counts double. Where nobody writes spaces, every two letters count as a word.
    var near = function (words) {
      var points = sets.map(function () { return 0; }), top = 0;
      words = words.join(" ").replace(/([a-z0-9])(?=[\u0e00-\u0e7f\u3040-\u30ff\u4e00-\u9fff])|([\u0e00-\u0e7f\u3040-\u30ff\u4e00-\u9fff])(?=[a-z0-9])/g, "$& ").replace(/[\u0e00-\u0e7f\u3040-\u30ff\u4e00-\u9fff]{3,}/g, function (t) { return t.split("").map(function (c, i) { return t.substr(i, 2); }).slice(0, -1).join(" "); }).split(" ");
      words.forEach(function (w) {
        // "nas" and "pin" are abbreviations, "how" and "the" are not
        for (var cut = 0, seen = [], part = w, short = sets.some(function (s) { return capital(s, w); }); cut < 4 && !seen.length && (!cut || w.length > cut + 3); cut++) seen = find([part = cut ? w.slice(0, -cut) : w], short);
        seen.forEach(function (s) { var i = sets.indexOf(s); points[i] += Math.log(sets.length / seen.length) * (s.own.indexOf(part) < 0 ? 1 : 2); top = Math.max(top, points[i]); });
      });
      var hits = sets.filter(function (s, i) { return points[i] >= .6 * top; });
      return top > 1 && hits.length < 41 ? hits : [];
    };
    var search = function () {
      var words = split(box.value), hits = find(words), short = find(words, true);
      // "nas" is a NAS, and not the beginning of "Nastavenia"; "hd" isn't the middle of "yhdessä".
      if (short.length && hits.length > 2 * short.length) hits = short;
      // Nothing? Words change their endings: "subtitling" is nearly "subtitles".
      for (var cut = 1; cut < 4 && !hits.length; cut++) hits = find(words.map(function (w) { return w.length > cut + 3 ? w.slice(0, -cut) : w; }));
      // Still nothing, or only one entry that has every word, down to the "how" and the "my"? It may be there by chance.
      var only = hits.length === 1 && hits[0];
      if (!hits.length || only && words.length > 1) hits = hits.concat(near(words).filter(function (s) { return s !== only; }));
      sets.forEach(function (s) { s.el.hidden = hits.indexOf(s) < 0; });
      parts.forEach(function (p) { p.el.hidden = !Array.prototype.some.call(p.sets, function (e) { return !e.hidden; }); });
      if (none) none.hidden = hits.length > 0;
      if (chips) chips.hidden = words.length > 0;
      var start = head.getBoundingClientRect().bottom + window.pageYOffset;
      if (words.length && window.pageYOffset > start) window.scrollTo(0, start);   // the hits begin under the box
      count.textContent = words.length ? put(count.getAttribute("data-some"), digits(hits.length), digits(sets.length)) : put(count.getAttribute("data-all"), digits(sets.length));
      if (words.length && (only || hits.length === 1)) (only || hits[0]).el.open = true;
      say();
    };
    var shown = function () { return sets.filter(function (s) { return !s.el.hidden; }); };
    var closed = function () { return shown().some(function (s) { return !s.el.open; }); };
    var say = function () { toggle.textContent = toggle.getAttribute(closed() ? "data-open" : "data-close"); };
    var goTo = function () {   // an address with an entry's name opens that entry
      var e = null;
      try { e = location.hash.length > 1 && document.getElementById(decodeURIComponent(location.hash.slice(1))); } catch (x) { /* not one of ours */ }
      if (!e) return;
      if (e.hidden || (e.closest && e.closest("[hidden]"))) { box.value = ""; search(); }
      if (e.className === "set") { e.open = true; e.scrollIntoView(); }
    };
    finder.hidden = false;
    page.style.scrollBehavior = "auto";   // the page is long: go there at once, not past everything
    box.addEventListener("input", search);
    box.addEventListener("keydown", function (e) { if (e.key === "Escape" && box.value) { e.preventDefault(); box.value = ""; search(); } });
    toggle.addEventListener("click", function () {
      var open = closed();
      shown().forEach(function (s) { s.el.open = open; });
      say();
    });
    sets.forEach(function (s) {
      s.el.addEventListener("toggle", say);
      s.el.querySelector("summary").addEventListener("click", function () {   // so that the address can be passed on
        if (!s.el.open) try { history.replaceState(null, "", "#" + s.el.id); } catch (x) { /* opened from a file */ }
      });
    });
    search(); goTo();
    window.addEventListener("hashchange", goTo);
  }

  // ---- The guide on the first page ----------------------------------------------------------
  var guide = document.querySelector(".guide");
  if (!guide) return;
  var wide = function () { return getComputedStyle(guide.querySelector(".g-now")).display !== "none"; };
  var rows = [], now = null, pressed = null, typed = "", typedAt = 0;
  var pic = guide.querySelector(".g-pic img"), of = guide.querySelector(".g-of"), title = guide.querySelector(".g-say h3"), about = guide.querySelector(".g-say p"), more = guide.querySelector(".g-say .more");

  function choose(cell, focus) {
    if (now === cell) { if (focus) cell.focus(); return; }
    if (now) { now.className = ""; now.setAttribute("tabindex", "-1"); now.row.el.className = "g-row"; }
    now = cell;
    cell.className = "on"; cell.setAttribute("tabindex", "0"); cell.row.el.className = "g-row on";
    of.textContent = cell.row.name; title.textContent = cell.querySelector("b").textContent; about.textContent = cell.querySelector("span").textContent;
    more.href = cell.getAttribute("href");
    var file = cell.getAttribute("data-pic") || cell.row.el.getAttribute("data-pic");
    if (pic.getAttribute("src") !== file) { pic.removeAttribute("srcset"); pic.src = file; pic.alt = cell.getAttribute("data-alt") || cell.row.el.getAttribute("data-alt"); }
    if (focus) cell.focus();
  }

  // The cell of another row that lies under or over this one, as on the TV.
  function beside(cell, row) {
    var box = cell.getBoundingClientRect(), reach = Math.min(box.width / 2, 60), x = mirrored ? box.right - reach : box.left + reach, best = row.cells[0];
    row.cells.forEach(function (c) { var b = c.getBoundingClientRect(); if (mirrored ? b.right >= x : b.left <= x) best = c; });
    return best;
  }

  each(guide.querySelectorAll(".g-row"), function (el) {
    var row = { el: el, name: el.querySelector(".g-ch").textContent.replace(/\s+/g, " ").trim(), cells: [] };
    each(el.querySelectorAll(".g-ps a"), function (cell) { cell.row = row; row.cells.push(cell); });
    rows.push(row);
  });

  function arrange() {   // one stop for the tab key, the arrows do the rest; on a phone all of them are plain links
    var w = wide();
    rows.forEach(function (row) { row.cells.forEach(function (c) { if (w && c !== now) c.setAttribute("tabindex", "-1"); else c.removeAttribute("tabindex"); }); });
  }
  choose(rows[0].cells[0]);
  arrange();
  window.addEventListener("resize", arrange);

  rows.forEach(function (row) {
    row.cells.forEach(function (cell) {
      cell.addEventListener("mouseenter", function () { if (wide() && !cell.touched) choose(cell); });
      cell.addEventListener("focus", function () { if (wide()) choose(cell); });
      cell.addEventListener("touchstart", function () { cell.touched = true; pressed = now === cell; }, { passive: true });
      cell.addEventListener("click", function (e) {   // with a finger the first tap shows, the second one opens
        if (wide() && cell.touched && !pressed) { e.preventDefault(); choose(cell); }
        cell.touched = false;
      });
    });
  });

  guide.addEventListener("keydown", function (e) {
    var cell = document.activeElement;
    if (!cell || !cell.row || !wide() || e.altKey || e.ctrlKey || e.metaKey) return;
    var r = rows.indexOf(cell.row), c = cell.row.cells.indexOf(cell), to = null;
    if (e.key === (mirrored ? "ArrowLeft" : "ArrowRight")) to = cell.row.cells[c + 1];
    else if (e.key === (mirrored ? "ArrowRight" : "ArrowLeft")) to = cell.row.cells[c - 1];
    else if (e.key === "ArrowDown") to = rows[r + 1] && beside(cell, rows[r + 1]);
    else if (e.key === "ArrowUp") to = rows[r - 1] && beside(cell, rows[r - 1]);
    else if (/^[0-9]$/.test(e.key)) {   // like on a remote: 1 and then 0 is row 10
      typed = Date.now() - typedAt < 1200 ? typed + e.key : e.key; typedAt = Date.now();
      var row = rows[typed - 1] || rows[e.key === "0" ? 9 : e.key - 1];
      to = row && row.cells[0];
    }
    if (to) { e.preventDefault(); choose(to, true); }
  });
})();
