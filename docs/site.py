#!/usr/bin/env python3
#
# This file is part of OpenTV.
# Copyright (C) 2026 The OpenTV Contributors
# Licensed under the GNU General Public License v3.0 or later.
#
"""
Looks after the website in this folder. The pages here are plain HTML in English; the other languages come from
languages/*.po. There is nothing to install.

  python3 docs/site.py build                         writes the whole website, all languages, into _site
  python3 docs/site.py check                         is everything in order, and what isn't translated?
  python3 docs/site.py languages                     brings languages/*.po up to date after a change to an English page
  python3 docs/site.py address https://new.example/  move the site to another address
  python3 docs/site.py name "New Name"               give the app another name on every page
  python3 docs/site.py numbers 45000 300             downloads and stars, on the first page

More about the website: docs/WEBSITE.md
"""
import json
import os
import re
import shutil
import sys
import tempfile
from html import unescape
from urllib.parse import unquote, urlsplit

import translate

HERE = os.path.dirname(os.path.abspath(__file__))
HEAVY = 300_000  # bytes; a picture larger than this is worth a look


def files(*endings, top=HERE):
    for folder, _, names in sorted(os.walk(top)):
        for name in sorted(names):
            if name.endswith(endings):
                yield os.path.relpath(os.path.join(folder, name), top)


def read(name, top=HERE):
    with open(os.path.join(top, name), encoding="utf-8") as f:
        return f.read()


def write(name, text):
    with open(os.path.join(HERE, name), "w", encoding="utf-8") as f:
        f.write(text)


def first(pattern, text):
    found = re.search(pattern, text, re.S)
    return unescape(found.group(1)) if found else None


def check():
    """Builds the website into a folder of its own and looks at every page in every language."""
    folder = tempfile.mkdtemp(prefix="site-")
    try:
        translate.build(folder)
        wrong, pages = look(folder)
    except ValueError as e:
        wrong, pages = [f"A page can't be read: {e}"], 0
    finally:
        shutil.rmtree(folder)
    wrong += app_names()
    units, open_ = translate.gaps() if pages else ({}, {})
    for text, (place, problems) in open_.items():
        for what in sorted(set(problems.values()) - {"changed", "missing"}):
            wrong.append(f"{place}, {', '.join(a for a, p in problems.items() if p == what)}: {what}  “{text[:60]}”")
    print("\n".join(wrong) if wrong else f"All in order: {pages} pages at {translate.address()}")

    # Not a fault: these stay English on the page until somebody translates them.
    whole = [x.address for x in translate.OTHERS if sum(x.address in p for _, p in open_.values()) == len(units)]
    if whole:
        print(f"\nNot translated at all: {', '.join(whole)}")
    for what, title in (("changed", "The English has changed since it was translated"), ("missing", "Not translated yet")):
        rows = []
        for text, (place, problems) in open_.items():
            where = [a for a, p in problems.items() if p == what and a not in whole]
            if where:
                rows.append(f"  {place}: “{text[:90]}{'…' if len(text) > 90 else ''}” ({'all languages' if len(where) == len(translate.OTHERS) else ', '.join(where)})")
        if rows:
            print(f"\n{title}, so it is shown in English ({len(rows)}):\n" + "\n".join(rows))
    if any(p == "changed" for _, q in open_.values() for p in q.values()):
        print("\npython3 docs/site.py languages puts the old English next to the new one in docs/languages/*.po.")
    return 1 if wrong else 0


def app_names():
    """The pages call everything what the app calls it. Does the app still say so?"""
    wrong, english = [], translate.app_texts("")
    if not english:
        return wrong
    tongues = [translate.Words(x, english) for x in translate.LANGUAGES]
    straight = lambda t: unescape(t).replace("’", "'").strip()
    for page in translate.PAGES:
        s = read(page)
        for key, name in re.findall(r'\sdata-s="([^"]+)"[^>]*><summary><b>(.*?)(?: <em>.*?)?</b>', s):
            if straight(english.get(key, "")) != straight(name):
                wrong.append(f"{page}: “{unescape(name)}” is now “{english[key]}” in the app" if key in english else f"{page}: the app no longer has “{unescape(name)}” ({key})")
        for key, name in sorted(set(re.findall(r'<app(?: s="([^"]+)")?>(.*?)</app>', s))):
            if not tongues[[x.address for x in translate.LANGUAGES].index("en")].keys.get(straight(name)):
                wrong.append(f"{page}: “{unescape(name)}” isn't a text of the app any more")
            elif any(w.own and not w.get(unescape(name), key or None) for w in tongues):
                wrong.append(f"{page}: the app has more than one text for “{unescape(name)}”; <app s=\"…\"> says which one is meant")
    return wrong


def look(top):
    base, wrong = translate.address(), []
    pages = [p for p in files(".html", top=top)]
    text = {p: read(p, top) for p in pages}
    ids = {p: re.findall(r'\sid="([^"]+)"', text[p]) for p in pages}
    sets = {p: set(ids[p]) for p in pages}
    listed, seen, frames, there = set(re.findall(r"<loc>([^<]+)</loc>", read("sitemap.xml", top))), {}, {}, {}

    def say(page, what):
        wrong.append(f"{page}: {what}")

    def exists(name):
        if name not in there:
            there[name] = os.path.isfile(os.path.join(top, name))
        return there[name]

    def local(page, link):
        """The file a link on this page leads to, and the place in it. None for links to other sites."""
        if re.match(r"(https?:|mailto:|data:|opentv:)", link):
            return None
        path, _, place = link.partition("#")
        path = path.partition("?")[0]
        target = os.path.normpath(os.path.join(os.path.dirname(page), unquote(path))) if path else page
        if os.path.isdir(os.path.join(top, target)):
            target = os.path.normpath(os.path.join(target, "index.html"))
        return target, place

    for page in pages:
        s = text[page]
        language = next((x for x in translate.OTHERS if page.startswith(x.address + "/")), translate.ENGLISH)
        where = base + (page[: -len("index.html")] if page.endswith("index.html") else page)
        title, about = first(r"<title>(.*?)</title>", s), first(r'<meta name="description" content="([^"]*)"', s)
        hidden = 'name="robots" content="noindex"' in s
        # One letter of Japanese, Korean or Chinese says as much as two of ours.
        dense = language.address in ("ja", "ko", "zh") and not (title or "").isascii()
        longest, shortest, most = (65, 70, 165) if language is translate.ENGLISH else (45, 30, 120) if dense else (75, 60, 200)
        if len(re.findall(r"<h1[ >]", s)) != 1:
            say(page, "needs exactly one h1")
        for one in {i for i in ids[page] if ids[page].count(i) > 1} if len(ids[page]) != len(sets[page]) else ():
            say(page, f"the id {one} is there twice")
        if f'<html lang="{language.tag}"' not in s or ('dir="rtl"' in s[:s.index("<head")]) != language.rtl:
            say(page, "says it is in another language")
        if not hidden:
            if not title or len(title) > longest:
                say(page, f"title missing or longer than {longest} letters: {title}")
            if not about or not shortest <= len(about) <= most:
                say(page, f"description should have {shortest} to {most} letters, has {len(about or '')}")
            for kind, value in (("title", title), ("description", about)):
                if seen.setdefault((kind, value, language.address), page) != page:
                    say(page, f"has the same {kind} as {seen[(kind, value, language.address)]}")
            if first(r'<link rel="canonical" href="([^"]+)"', s) != where:
                say(page, f"canonical address should be {where}")
            if first(r'<meta property="og:url" content="([^"]+)"', s) != where:
                say(page, f"og:url should be {where}")
            if where not in listed:
                say(page, "is missing in sitemap.xml")
            tongues = dict(re.findall(r'<link rel="alternate" hreflang="([^"]+)" href="([^"]+)">', s))
            if set(tongues) != {x.tag for x in translate.LANGUAGES} | {"x-default"} or tongues[language.tag] != where or not set(tongues.values()) <= listed:
                say(page, "doesn't name the same page in all languages")
        elif where in listed:
            say(page, "is in sitemap.xml, but hidden from search engines")

        # Links, pictures and scripts of our own: is each of them there?
        links = re.findall(r'\s(?:href|src|data-pic)="([^"]*)"', re.sub(r"<base [^>]*>", "", s))
        links += [part.split()[0] for value in re.findall(r'srcset="([^"]*)"', s) for part in value.split(",")]
        links += re.findall(re.escape(base) + r'(assets/[^"\s]+)', s) if page == "index.html" else []
        for link in sorted({unescape(x) for x in links}):
            goes = local(page, link)
            if goes and not exists(goes[0]):
                say(page, f"leads to nothing: {link}")
            elif goes and goes[1] and goes[0] in sets and goes[1] not in sets[goes[0]]:
                say(page, f"there is no {goes[1]} in {goes[0]}")

        # Nothing may be loaded from other sites: the visitor's address is nobody else's business.
        for tag in re.findall(r"<(?:script|img|iframe|source|video|audio)\b[^>]*\ssrc(?:set)?=\"(?:https?:)?//[^>]*>", s):
            say(page, f"loads something from another site: {tag[:90]}")
        for tag in re.findall(r'<link\b[^>]*>', s):
            if re.search(r'href="(?:https?:)?//', tag) and 'rel="canonical"' not in tag and 'rel="alternate" hreflang' not in tag:
                say(page, f"loads something from another site: {tag[:90]}")
        for tag in re.findall(r"<img\b[^>]*>", s):
            if not re.search(r'\salt="[^"]', tag) or "width=" not in tag or "height=" not in tag:
                say(page, f"a picture needs alt, width and height: {tag[:90]}")
        for block in re.findall(r'<script type="application/ld\+json">(.*?)</script>', s, re.S):
            try:
                json.loads(block)
            except ValueError as e:
                say(page, f"structured data can't be read: {e}")
        if re.search(r"[\w.+-]+@[\w-]+\.\w", re.sub(r"<[^>]*>", " ", s).replace("name:password@server", "")):
            say(page, "shows an e-mail address")
        if "<header" in s and not page.endswith("404.html"):
            up = "../" * page.count("/") or "./"
            frame = "".join(re.findall(r"<header.*?</header>|<footer.*?</footer>", s, re.S))
            frame = re.sub(r'\s+aria-current="page"|<div class="langs".*?</div>', "", frame, flags=re.S)
            frames.setdefault(language.address, {})[page] = re.sub(r'"(?:\.\./|\./)*(features|install|help|settings|privacy|thanks)/"', r'"\1/"', re.sub(r'"(?:\.\./|\./)+"', '"/"', frame))

    for same in frames.values():
        if len(set(same.values())) > 1:
            usual = max(same.values(), key=list(same.values()).count)
            wrong += [f"{p}: its header or footer differs from the other pages" for p, f in same.items() if f != usual]
    for style in files(".css", top=top):
        for link in re.findall(r"url\(\"?([^)\"]+)", read(style, top)):
            if re.match(r"(https?:)?//", link) or not os.path.isfile(os.path.join(top, os.path.dirname(style), link)):
                wrong.append(f"{style}: {link} is not a file of ours")
    for picture in files(".webp", ".png", ".jpg", top=top):
        size = os.path.getsize(os.path.join(top, picture))
        if picture.startswith("assets") and size > HEAVY:
            wrong.append(f"{picture}: {size // 1000} KB is a lot for a website")
    for place in listed:
        if not exists(os.path.join(place[len(base):], "index.html")):
            wrong.append(f"sitemap.xml: {place} doesn't exist")
    for what in ("downloads", "stars"):
        if len(re.findall(rf"<b data-{what}>\d{{1,3}}(?:,\d{{3}})*</b>", text["index.html"])) != 1:
            wrong.append(f"index.html: the number of {what} should be there once, as 1,234")
    if f"{base}sitemap.xml" not in read("robots.txt", top):
        wrong.append("robots.txt: names another address")
    return wrong, len(pages)


def move(new):
    if not re.fullmatch(r"https://[\w.-]+(/[\w./-]*)?", new):
        sys.exit("The address has to look like https://name.example/ or https://name.example/folder/")
    old, new = translate.address(), new.rstrip("/") + "/"
    short = lambda a: re.sub(r"^https?://", "", a)
    for name in files(".html", ".txt"):
        s = before = read(name)
        s = s.replace(old, new)
        # The address people type on their TV. It may be broken before the last folder on a narrow screen.
        s = re.sub(r"(data-short>)[^<]*(?:<wbr>[^<]*)?(<)", lambda m: f"{m[1]}{short(new)}apk{m[2]}" if short(new).count("/") < 2 else f"{m[1]}{short(new).split('/')[0]}/<wbr>{short(new).split('/', 1)[1]}apk{m[2]}", s)
        if name == "404.html":
            s = re.sub(r'<base href="[^"]*">', f'<base href="{urlsplit(new).path}">', s)
            s = re.sub(r'(\+ "/" : )"[^"]*"', rf'\g<1>"{urlsplit(new).path}"', s)
        if s != before:
            write(name, s)
            print("changed", name)
    print(f"\nThe pages now say {new}\nWhat else has to know about it is listed in docs/WEBSITE.md.")


def rename(new):
    old = first(r'<meta property="og:site_name" content="([^"]+)"', read("index.html"))
    if not new.strip() or re.search(r'[<>"&]', new):
        sys.exit("That name can't be used on a web page as it is.")
    for name in files(".html", ".po"):
        # Addresses on other sites keep the old name in them, until those sites change.
        parts = re.split(r'(="https?://[^"]*"|^#: .*$)', read(name), flags=re.M)
        after = "".join(p if i % 2 else re.sub(rf"(?<![A-Za-z0-9_]){re.escape(old)}(?![A-Za-z0-9_])", new, p) for i, p in enumerate(parts))
        if after != "".join(parts):
            write(name, after)
            print("changed", name)
    print(f"\n{old} is now called {new} on every page. The pictures still show the app's old name.")


def numbers(downloads, stars):
    """Counted by .github/workflows/pages.yml every hour, just before it publishes the pages."""
    if not (downloads.isdigit() and stars.isdigit() and int(downloads) and int(stars)):
        sys.exit(f"These are no numbers to show: {downloads!r}, {stars!r}")
    s = read("index.html")
    for what, number in (("downloads", downloads), ("stars", stars)):
        s, places = re.subn(rf"(<b data-{what}>)[^<]*", rf"\g<1>{int(number):,}", s)
        if places != 1:
            sys.exit(f"There should be one place for the {what}, not {places}")
    write("index.html", s)
    print(f"{int(downloads):,} downloads, {int(stars):,} stars")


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
    elif what[:1] == ["build"] and len(what) < 3:
        out = os.path.abspath(what[1] if len(what) == 2 else os.path.join(HERE, "..", "_site"))
        if os.path.isdir(out) and not os.path.isfile(os.path.join(out, "sitemap.xml")) and os.listdir(out):
            sys.exit(f"{out} holds something else, and building would empty it.")
        print(f"{translate.build(out)} pages in {len(translate.LANGUAGES)} languages: {out}")
    elif what == ["languages"]:
        translate.update()
    else:
        print(__doc__.strip())
