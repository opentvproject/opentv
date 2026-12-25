#!/usr/bin/env python3
#
# This file is part of OpenTV.
# Copyright (C) 2026 The OpenTV Contributors
# Licensed under the GNU General Public License v3.0 or later.
#
"""
Looks after the website in this folder. The pages are plain HTML, so there is nothing to install or build.

  python3 docs/site.py check                         is everything in order?
  python3 docs/site.py address https://new.example/  move the site to another address
  python3 docs/site.py name "New Name"               give the app another name on every page
  python3 docs/site.py numbers 45000 300             downloads and stars, on the first page
  python3 docs/site.py fresh                         no browser uses an old style sheet for a new page

More about the website: docs/WEBSITE.md
"""
import hashlib
import json
import os
import re
import sys
from html import unescape
from urllib.parse import unquote, urlsplit

HERE = os.path.dirname(os.path.abspath(__file__))
HEAVY = 300_000  # bytes; a picture larger than this is worth a look


def files(*endings):
    for folder, _, names in sorted(os.walk(HERE)):
        for name in sorted(names):
            if name.endswith(endings):
                yield os.path.relpath(os.path.join(folder, name), HERE)


def read(name):
    with open(os.path.join(HERE, name), encoding="utf-8") as f:
        return f.read()


def write(name, text):
    with open(os.path.join(HERE, name), "w", encoding="utf-8") as f:
        f.write(text)


def first(pattern, text):
    found = re.search(pattern, text, re.S)
    return unescape(found.group(1)) if found else None


def address_now():
    """The one place that says where the site lives: the canonical address of the first page."""
    return first(r'<link rel="canonical" href="([^"]+)"', read("index.html"))


def check():
    base, wrong = address_now(), []
    pages = list(files(".html"))
    text = {p: read(p) for p in pages}
    ids = {p: re.findall(r'\sid="([^"]+)"', text[p]) for p in pages}
    listed, seen, frames = re.findall(r"<loc>([^<]+)</loc>", read("sitemap.xml")), {}, {}

    def say(page, what):
        wrong.append(f"{page}: {what}")

    def local(page, link):
        """The file a link on this page leads to, and the place in it. None for links to other sites."""
        if re.match(r"(https?:|mailto:|data:|opentv:)", link):
            return None
        path, _, place = link.partition("#")
        path = path.partition("?")[0]
        folder = "" if page == "404.html" else os.path.dirname(page)
        target = os.path.normpath(os.path.join(folder, unquote(path))) if path else page
        if os.path.isdir(os.path.join(HERE, target)):
            target = os.path.normpath(os.path.join(target, "index.html"))
        return target, place

    for page in pages:
        s = text[page]
        where = base + (page[: -len("index.html")] if page.endswith("index.html") else page)
        title, about = first(r"<title>(.*?)</title>", s), first(r'<meta name="description" content="([^"]*)"', s)
        hidden = 'name="robots" content="noindex"' in s
        if len(re.findall(r"<h1[ >]", s)) != 1:
            say(page, "needs exactly one h1")
        for one in {i for i in ids[page] if ids[page].count(i) > 1}:
            say(page, f"the id {one} is there twice")
        if not hidden:
            if not title or len(title) > 65:
                say(page, f"title missing or longer than 65 letters: {title}")
            if not about or not 70 <= len(about) <= 165:
                say(page, f"description should have 70 to 165 letters, has {len(about or '')}")
            for kind, value in (("title", title), ("description", about)):
                if seen.setdefault((kind, value), page) != page:
                    say(page, f"has the same {kind} as {seen[(kind, value)]}")
            if first(r'<link rel="canonical" href="([^"]+)"', s) != where:
                say(page, f"canonical address should be {where}")
            if first(r'<meta property="og:url" content="([^"]+)"', s) != where:
                say(page, f"og:url should be {where}")
            if where not in listed:
                say(page, "is missing in sitemap.xml")
        elif where in listed:
            say(page, "is in sitemap.xml, but hidden from search engines")

        # Links, pictures and scripts of our own: is each of them there?
        links = re.findall(r'\s(?:href|src|data-pic)="([^"]*)"', re.sub(r"<base [^>]*>", "", s))
        links += [part.split()[0] for value in re.findall(r'srcset="([^"]*)"', s) for part in value.split(",")]
        links += re.findall(re.escape(base) + r'(assets/[^"\s]+)', s) if page == "index.html" else []
        for link in sorted({unescape(x) for x in links}):
            goes = local(page, link)
            if goes and not os.path.isfile(os.path.join(HERE, goes[0])):
                say(page, f"leads to nothing: {link}")
            elif goes and goes[1] and goes[0] in ids and goes[1] not in ids[goes[0]]:
                say(page, f"there is no {goes[1]} in {goes[0]}")

        # Nothing may be loaded from other sites: the visitor's address is nobody else's business.
        for tag in re.findall(r"<(?:script|img|iframe|source|video|audio)\b[^>]*\ssrc(?:set)?=\"(?:https?:)?//[^>]*>", s):
            say(page, f"loads something from another site: {tag[:90]}")
        for tag in re.findall(r'<link\b[^>]*>', s):
            if re.search(r'href="(?:https?:)?//', tag) and 'rel="canonical"' not in tag:
                say(page, f"loads something from another site: {tag[:90]}")
        for tag in re.findall(r"<img\b[^>]*>", s):
            if not re.search(r'\salt="[^"]', tag) or "width=" not in tag or "height=" not in tag:
                say(page, f"a picture needs alt, width and height: {tag[:90]}")
        for block in re.findall(r'<script type="application/ld\+json">(.*?)</script>', s, re.S):
            try:
                json.loads(block)
            except ValueError as e:
                say(page, f"structured data can't be read: {e}")
        if re.search(r"[\w.+-]+@[\w-]+\.\w", re.sub(r"<[^>]*>", " ", s)) and "name:password@server" not in s:
            say(page, "shows an e-mail address")
        if "<header" in s and page != "404.html":
            up = "../" * page.count("/") or "./"
            frame = "".join(re.findall(r"<header.*?</header>|<footer.*?</footer>", s, re.S))
            frames[page] = re.sub(r'\s+aria-current="page"', "", frame).replace(f'"{up}', '"')

    if len(set(frames.values())) > 1:
        usual = max(frames.values(), key=list(frames.values()).count)
        wrong += [f"{p}: its header or footer differs from the other pages" for p, f in frames.items() if f != usual]
    # The settings page calls everything what the app calls it. Does the app still say so?
    names = os.path.join(HERE, "..", "app", "src", "main", "res", "values", "strings.xml")
    if os.path.isfile(names) and "settings/index.html" in text:
        with open(names, encoding="utf-8") as f:
            app = dict(re.findall(r'<string name="([^"]+)"[^>]*>(.*?)</string>', f.read(), re.S))
        plain = lambda t: unescape(t).replace("\\'", "'").replace("’", "'").strip()
        for key, name in re.findall(r'\sdata-s="([^"]+)"[^>]*><summary><b>(.*?)(?: <em>.*?)?</b>', text["settings/index.html"]):
            if plain(app.get(key, "")) != plain(name):
                wrong.append(f"settings/index.html: “{unescape(name)}” is now “{plain(app[key])}” in the app" if key in app else f"settings/index.html: the app no longer has “{unescape(name)}” ({key})")
    for style in files(".css"):
        for link in re.findall(r"url\(\"?([^)\"]+)", read(style)):
            if re.match(r"(https?:)?//", link) or not os.path.isfile(os.path.join(HERE, os.path.dirname(style), link)):
                wrong.append(f"{style}: {link} is not a file of ours")
    for picture in files(".webp", ".png", ".jpg"):
        size = os.path.getsize(os.path.join(HERE, picture))
        if picture.startswith("assets") and size > HEAVY:
            wrong.append(f"{picture}: {size // 1000} KB is a lot for a website")
    for place in listed:
        if not os.path.isfile(os.path.join(HERE, place[len(base):], "index.html")):
            wrong.append(f"sitemap.xml: {place} doesn't exist")
    for what in ("downloads", "stars"):
        if len(re.findall(rf"<b data-{what}>\d{{1,3}}(?:,\d{{3}})*</b>", text["index.html"])) != 1:
            wrong.append(f"index.html: the number of {what} should be there once, as {{:,}}".replace("{:,}", "1,234"))
    if f"{base}sitemap.xml" not in read("robots.txt"):
        wrong.append("robots.txt: names another address")
    print("\n".join(wrong) if wrong else f"All in order: {len(pages)} pages at {base}")
    return 1 if wrong else 0


def move(new):
    if not re.fullmatch(r"https://[\w.-]+(/[\w./-]*)?", new):
        sys.exit("The address has to look like https://name.example/ or https://name.example/folder/")
    old, new = address_now(), new.rstrip("/") + "/"
    short = lambda a: re.sub(r"^https?://", "", a)
    for name in files(".html", ".xml", ".txt"):
        s = before = read(name)
        s = s.replace(old, new)
        # The address people type on their TV. It may be broken before the last folder on a narrow screen.
        s = re.sub(r"(data-short>)[^<]*(?:<wbr>[^<]*)?(<)", lambda m: f"{m[1]}{short(new)}apk{m[2]}" if short(new).count("/") < 2 else f"{m[1]}{short(new).split('/')[0]}/<wbr>{short(new).split('/', 1)[1]}apk{m[2]}", s)
        if name == "404.html":
            s = re.sub(r'<base href="[^"]*">', f'<base href="{urlsplit(new).path}">', s)
        if s != before:
            write(name, s)
            print("changed", name)
    print(f"\nThe pages now say {new}\nWhat else has to know about it is listed in docs/WEBSITE.md.")


def rename(new):
    old = first(r'<meta property="og:site_name" content="([^"]+)"', read("index.html"))
    if not new.strip() or re.search(r'[<>"&]', new):
        sys.exit("That name can't be used on a web page as it is.")
    for name in files(".html"):
        # Addresses on other sites keep the old name in them, until those sites change.
        parts = re.split(r'(="https?://[^"]*")', read(name))
        after = "".join(p if i % 2 else re.sub(rf"\b{re.escape(old)}\b", new, p) for i, p in enumerate(parts))
        if after != "".join(parts):
            write(name, after)
            print("changed", name)
    print(f"\n{old} is now called {new} on every page. The pictures still show the app's old name.")


def numbers(downloads, stars):
    """Counted by .github/workflows/pages.yml every day, just before it publishes the pages."""
    if not (downloads.isdigit() and stars.isdigit() and int(downloads) and int(stars)):
        sys.exit(f"These are no numbers to show: {downloads!r}, {stars!r}")
    s = read("index.html")
    for what, number in (("downloads", downloads), ("stars", stars)):
        s, places = re.subn(rf"(<b data-{what}>)[^<]*", rf"\g<1>{int(number):,}", s)
        if places != 1:
            sys.exit(f"There should be one place for the {what}, not {places}")
    write("index.html", s)
    print(f"{int(downloads):,} downloads, {int(stars):,} stars")


def fresh():
    """Done by .github/workflows/pages.yml just before it publishes the pages: site.css becomes site.css?v=1a2b3c4d.
    Browsers keep a style sheet for ten minutes. Under the same address, somebody who was here a moment ago would
    see the new page in the old one's clothes."""
    for name in ("site.css", "site.js"):
        with open(os.path.join(HERE, "assets", name), "rb") as f:
            version = hashlib.sha256(f.read()).hexdigest()[:8]
        pages = 0
        for page in files(".html"):
            old = read(page)
            new = re.sub(rf"(assets/{re.escape(name)})(\?v=\w+)?\"", rf'\g<1>?v={version}"', old)
            if new != old:
                write(page, new)
                pages += 1
        print(f"{name}?v={version} on {pages} pages")


if __name__ == "__main__":
    what = sys.argv[1:]
    if what == ["check"]:
        sys.exit(check())
    elif len(what) == 2 and what[0] == "address":
        move(what[1])
    elif len(what) == 2 and what[0] == "name":
        rename(what[1])
    elif len(what) == 3 and what[0] == "numbers":
        numbers(*what[1:])
    elif what == ["fresh"]:
        fresh()
    else:
        print(__doc__.strip())
