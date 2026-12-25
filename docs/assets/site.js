/*
  This file is part of OpenTV.
  Copyright (C) 2026 The OpenTV Contributors
  Licensed under the GNU General Public License v3.0 or later.

  The little the website does by itself: the newest version's number, the copy button, and the guide on the
  first page. Everything on the site works without it. Plain old JavaScript, for the browsers on older TV boxes.
*/
(function () {
  "use strict";
  var OWNER = "opentvproject", REPO = "opentv";
  var each = function (list, f) { Array.prototype.forEach.call(list, f); };
  var all = function (what) { return document.querySelectorAll(what); };
  var root = document.documentElement.getAttribute("data-root") || "./";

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
        say(ok ? "Copied" : "Not possible here");
      };
      if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(text).then(function () { say("Copied"); }, byHand);
      else byHand();
    });
  });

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
      if (!r || !r.v) return;
      each(places, function (p) {
        var date = r.d ? new Date(r.d).toLocaleDateString(document.documentElement.lang === "en" ? "en-GB" : undefined, { day: "numeric", month: "long", year: "numeric" }) : "";
        p.textContent = "Version " + r.v + (date ? ", " + date : "") + (r.s ? " · " + Math.round(r.s / 1048576) + " MB" : "");
      });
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

  // ---- The guide on the first page ----------------------------------------------------------
  var guide = document.querySelector(".guide");
  if (!guide) return;
  var wide = function () { return getComputedStyle(guide.querySelector(".g-now")).display !== "none"; };
  var rows = [], now = null, pressed = null;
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
    var box = cell.getBoundingClientRect(), x = box.left + Math.min(box.width / 2, 60), best = row.cells[0];
    row.cells.forEach(function (c) { if (c.getBoundingClientRect().left <= x) best = c; });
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
    if (e.key === "ArrowRight") to = cell.row.cells[c + 1];
    else if (e.key === "ArrowLeft") to = cell.row.cells[c - 1];
    else if (e.key === "ArrowDown") to = rows[r + 1] && beside(cell, rows[r + 1]);
    else if (e.key === "ArrowUp") to = rows[r - 1] && beside(cell, rows[r - 1]);
    else if (/^[0-9]$/.test(e.key)) { var row = rows[e.key === "0" ? 9 : e.key - 1]; to = row && row.cells[0]; }
    if (to) { e.preventDefault(); choose(to, true); }
  });
})();
