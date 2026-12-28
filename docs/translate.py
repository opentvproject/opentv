#
# This file is part of OpenTV.
# Copyright (C) 2026 The OpenTV Contributors
# Licensed under the GNU General Public License v3.0 or later.
#
"""
The website in other languages. docs/site.py uses it, and docs/WEBSITE.md says how to translate.

The English pages are the only source. languages/de.po has the German for each of their sentences, and this puts the
two together. A sentence that has no translation, or one that doesn't fit any more, stays English on the page.

A sentence is what an element has of its own text. Its tags lose their attributes, so that nobody has to copy a link:
<a>here</a>, or <a1>here</a1> and <a2>there</a2>. {Playback buffer} is a word of the app: in the English page it is
<app>Playback buffer</app>, and the app's own strings.xml says what it is in the other language. {version} is the number
in the English sentence, such as 0.17.3, so that a new one doesn't need 31 new translations.
"""
import collections
import difflib
import hashlib
import html
import json
import os
import re
import shutil
from urllib.parse import urljoin

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(HERE, "..", "app", "src", "main", "res")
PAGES = ["index.html", "features/index.html", "install/index.html", "settings/index.html", "help/index.html",
         "privacy/index.html", "thanks/index.html", "404.html"]

# address: where it is on the site, and the name of its .po file; app: where the app has its texts; tag: for browsers and
# search engines; group: between the thousands of a number. barlow: do our own letters have all that it needs?
Language = collections.namedtuple("Language", "address app name tag group barlow rtl")
LANGUAGES = [Language(*x) for x in [
    ("id", "in", "Bahasa Indonesia", "id", ".", True, False),
    ("cs", "cs", "Čeština", "cs", "\u00a0", False, False),
    ("da", "da", "Dansk", "da", ".", True, False),
    ("de", "de", "Deutsch", "de", ".", True, False),
    ("en", "", "English", "en", ",", True, False),
    ("es", "es", "Español", "es", ".", True, False),
    ("fr", "fr", "Français", "fr", "\u202f", True, False),
    ("hr", "hr", "Hrvatski", "hr", ".", False, False),
    ("it", "it", "Italiano", "it", ".", True, False),
    ("hu", "hu", "Magyar", "hu", "\u00a0", False, False),
    ("nl", "nl", "Nederlands", "nl", ".", True, False),
    ("nb", "nb", "Norsk", "nb", "\u00a0", True, False),
    ("pl", "pl", "Polski", "pl", "\u00a0", False, False),
    ("pt", "pt", "Português", "pt", "\u00a0", True, False),
    ("pt-br", "pt-rBR", "Português (Brasil)", "pt-BR", ".", True, False),
    ("ro", "ro", "Română", "ro", ".", False, False),
    ("sk", "sk", "Slovenčina", "sk", "\u00a0", False, False),
    ("fi", "fi", "Suomi", "fi", "\u00a0", True, False),
    ("sv", "sv", "Svenska", "sv", "\u00a0", True, False),
    ("vi", "vi", "Tiếng Việt", "vi", ".", False, False),
    ("tr", "tr", "Türkçe", "tr", ".", False, False),
    ("el", "el", "Ελληνικά", "el", ".", False, False),
    ("bg", "bg", "Български", "bg", "\u00a0", False, False),
    ("ru", "ru", "Русский", "ru", "\u00a0", False, False),
    ("uk", "uk", "Українська", "uk", "\u00a0", False, False),
    ("ar", "ar", "العربية", "ar", ",", False, True),
    ("fa", "fa", "فارسی", "fa", ",", False, True),
    ("hi", "hi", "हिन्दी", "hi", ",", False, False),
    ("th", "th", "ไทย", "th", ",", False, False),
    ("ja", "ja", "日本語", "ja", ",", False, False),
    ("zh", "zh", "简体中文", "zh-Hans", ",", False, False),
    ("ko", "ko", "한국어", "ko", ",", False, False),
]]
ENGLISH = next(x for x in LANGUAGES if x.address == "en")
OTHERS = [x for x in LANGUAGES if x is not ENGLISH]

# The same in every language.
NAMES = {"OpenTV", "GitHub", "GitHub Sponsors", "Google Play", "PayPal", "Reddit", "Reddit: r/OpenTVProject", "Android",
         "Plex", "Tvheadend", "Plex, Jellyfin, Emby", "HDHomeRun, Tvheadend", "IntroDB", "TMDB", "Trakt", "OpenSubtitles",
         "OK", "PIN", "User-Agent", "Xtream Codes", "HDHomeRun", "Apple TV", "App Store", "HLS", "MPEG-TS"}
SPLIT = {"ar": "، ", "fa": "، ", "ja": "、", "zh": "、"}   # between the parts of a list; elsewhere a comma

WORDS = "alt|aria-label|placeholder|data-alt|data-l|data-w|data-hint|data-done|data-failed|data-open|data-close|data-all|data-some|data-version"
VOID = {"img", "input", "meta", "link", "br", "wbr", "hr", "base", "source"}
INLINE = {"a", "b", "i", "em", "strong", "span", "code", "kbd", "small", "app", "wbr"}
TOKEN = re.compile(r"<!--.*?-->|<(script|style|svg)\b.*?</\1>|<!DOCTYPE[^>]*>|</?[a-zA-Z](?:\"[^\"]*\"|'[^']*'|[^\"'>])*>|[^<]+", re.S)
ADDRESS = re.compile(r"(?:[\w-]+\.)+[a-z]{2,}(?:/\S*)?,?")
SPACE = re.compile(r"[ \t\r\n]+")
letters = lambda t: re.search(r"[^\W\d_]", t)


# ---- the app's own words -----------------------------------------------------------------------------------------
def app_texts(folder):
    name = os.path.join(APP, "values" + (f"-{folder}" if folder else ""), "strings.xml")
    if not os.path.isfile(name):
        return {}
    with open(name, encoding="utf-8") as f:
        found = re.findall(r'<string name="([^"]+)"[^>]*>(.*?)</string>', f.read(), re.S)
    plain = lambda t: re.sub(r"\\(.)", lambda m: {"n": " "}.get(m[1], m[1]), html.unescape(t).strip().strip('"'))
    return {key: re.sub(r"^[●■▶🔔📺★✓\s]+", "", SPACE.sub(" ", plain(text))) for key, text in found}


class Words:
    """What the app calls something in one language."""
    CUTS = [(" (", r"\s*[(（]"), (" — ", r"\s*[—–:：]\s*|\s+-\s+"), (": ", r"\s*[:：]"), ("…", r"\s*(?:…|\.\.\.)")]

    def __init__(self, language, english):
        self.english, self.own = english, app_texts(language.app)
        self.keys = collections.defaultdict(list)
        for key, text in english.items():
            self.keys[text.replace("’", "'")].append((key, None))
        parts = collections.defaultdict(list)   # “Original playlist” is the beginning of “Original playlist (keep channels …)”
        for key, text in english.items():
            for mark, cut in self.CUTS:
                if mark in text:
                    parts[text.replace("’", "'").split(mark)[0]].append((key, cut))
                    break
        for name in parts:
            self.keys.setdefault(name, parts[name])
        self.parts = parts

    def get(self, name, key=None):
        """The app's word, or None. With two different words for one English one, the page has to say which."""
        name = name.replace("’", "'")
        found = [(k, cut) for k, cut in self.keys.get(name, []) + (self.parts.get(name, []) if key else []) if key in (None, k)]
        texts = []
        for k, cut in found:
            text = self.own.get(k)
            if text and "%" in (re.split(cut, text)[0] if cut else text):
                text = None
            texts.append(nice(re.split(cut, text)[0] if cut else text) if text else None)
        return texts[0] if texts and texts[0] and len(set(texts)) == 1 else None

    def of(self, key):
        text = self.own.get(key)
        return nice(text) if text else None


def nice(text):
    return re.sub(r"(?<=\w)'(?=\w)", "’", text)


# ---- a page as a tree --------------------------------------------------------------------------------------------
class Node:
    __slots__ = ("tag", "open", "kids", "close")

    def __init__(self, tag, start):
        self.tag, self.open, self.kids, self.close = tag, start, [], ""

    def __str__(self):
        return self.open + "".join(map(str, self.kids)) + self.close


def parse(text):
    root = Node("", "")
    way = [root]
    for m in TOKEN.finditer(text):
        t = m[0]
        if t[0] != "<":
            way[-1].kids.append(t)
        elif t.startswith("</"):
            if way[-1].tag != t[2:-1].strip().lower():
                raise ValueError(f"{t} closes {way[-1].open or 'nothing'}")
            way.pop().close = t
        else:
            tag = "" if m[1] or t[1] == "!" else re.match(r"<([\w-]+)", t)[1].lower()
            node = Node(tag, t)
            way[-1].kids.append(node)
            if tag and tag not in VOID and not t.endswith("/>"):
                way.append(node)
    if len(way) > 1:
        raise ValueError(f"{way[-1].open} is never closed")
    return root


def find(node, tag):
    return next(k for k in node.kids if isinstance(k, Node) and k.tag == tag)


def text_of(node):
    return html.unescape(node) if isinstance(node, str) else "".join(text_of(k) for k in node.kids)


VERSION = re.compile(r"(?<![\d.])\d+\.\d+\.\d+(?!\.?\d)")


class Unit:
    """One sentence, as the translator sees it, and the tags that belong to it."""

    def __init__(self, kids):
        self.tags, self.codes, self.apps = {}, {}, {}
        opens = collections.defaultdict(list)
        self._look(kids, opens)
        self.numbers = {(tag, o): f"{tag}{i + 1}" if len(os_) > 1 else tag for tag, os_ in opens.items() for i, o in enumerate(os_)}
        self.count = collections.Counter()
        self.text = SPACE.sub(" ", "".join(self._pack(k) for k in kids)).strip()

    def _look(self, kids, opens):
        for k in kids:
            if isinstance(k, Node) and k.tag not in ("app", "code", "kbd", "wbr", "") and not self._loose(k):
                if k.open not in opens[k.tag]:
                    opens[k.tag].append(k.open)
            if isinstance(k, Node) and k.tag not in ("code", "kbd"):
                self._look(k.kids, opens)

    def _version(self, number):
        self.apps["version"], self.version = None, number[0]
        return "{version}"

    @staticmethod
    def _loose(node):   # only keeps an English word together
        return node.tag == "span" and 'class="nb"' in node.open

    def _pack(self, k):
        if isinstance(k, str):
            return VERSION.sub(self._version, html.unescape(k))
        if k.tag in ("wbr", ""):
            return ""
        if k.tag == "app":
            name = text_of(k)
            self.apps[name] = (re.search(r'\ss="([^"]+)"', k.open) or [None, None])[1]
            return "{" + name + "}"
        if k.tag in ("code", "kbd"):
            self.codes[f"<{k.tag}>{text_of(k)}</{k.tag}>"] = str(k)
            return f"<{k.tag}>{text_of(k)}</{k.tag}>"
        inside = "".join(self._pack(x) for x in k.kids)
        if self._loose(k):
            return inside
        name = self.numbers[(k.tag, k.open)]
        self.tags[name] = (k.open, k.close)
        self.count[name] += 1
        return f"<{name}>{inside}</{name}>"

    def fill(self, translation, words):
        """The translation as HTML, with the links and the app's words back in it. Says what is wrong with it otherwise."""
        out, way, used, named, codes = [], [], collections.Counter(), set(), []
        if "\t" in translation:
            raise ValueError("there is a tab in it: was a note copied along?")
        for part in re.split(r"(<(?:code|kbd)>.*?</(?:code|kbd)>|</?\w+>|\{[^{}]*\})", translation):
            if re.match(r"<(code|kbd)>", part):
                if part not in self.codes:
                    raise ValueError(f"{part} isn't in the English sentence")
                codes.append(part)
                out.append(self.codes[part])
            elif re.fullmatch(r"<\w+>", part):
                if part[1:-1] not in self.tags:
                    raise ValueError(f"{part} isn't in the English sentence")
                way.append(part[1:-1])
                used[part[1:-1]] += 1
                out.append(self.tags[part[1:-1]][0])
            elif part.startswith("</"):
                if not way or way[-1] != part[2:-1]:
                    raise ValueError(f"{part} is in the wrong place")
                out.append(self.tags[way.pop()][1])
            elif part.startswith("{"):
                if part[1:-1] not in self.apps:
                    raise ValueError(f"{part} isn't in the English sentence")
                named.add(part[1:-1])
                out.append(self.version if part == "{version}" else html.escape(words.get(part[1:-1], self.apps[part[1:-1]]) or part[1:-1], False))
            else:
                if re.search(r"[<>{}]", part):
                    raise ValueError(f"something is left over: {part.strip()[:60]}")
                out.append(html.escape(part, False))
        if way or used != self.count or named != set(self.apps) or sorted(set(codes)) != sorted(self.codes):
            lacks = [f"<{t}>" for t in self.count if used[t] != self.count[t]] + ["{%s}" % n for n in self.apps if n not in named]
            lacks += [c for c in self.codes if c not in codes]
            raise ValueError("not the same tags and names as in English: " + ", ".join(lacks or way))
        return "".join(out)


def own_words(text):
    """Does it need a translator? Not if it's only names of the app with arrows between them."""
    rest = re.sub(r"\{[^{}]*\}|<(code|kbd)>.*?</\1>|</?\w+>", "", text)
    return bool(letters(rest)) and text not in NAMES and not ADDRESS.fullmatch(text)


# ---- finding the sentences --------------------------------------------------------------------------------------
class Reader:
    """Walks through a page. get(unit, place, kind) gives a translation as HTML, or None to leave it as it is."""

    def __init__(self, get, place, mark=""):
        self.get, self.place, self.mark = get, place, mark

    def attributes(self, node):
        def change(m):
            if m[1] == "data-w" and not m[2].strip():
                return m[0]
            unit = Unit([m[2]])
            new = self.get(unit, self.place, m[1]) if unit.text else None
            return m[0] if new is None else f' {m[1]}="{html.escape(html.unescape(new))}"'
        return re.sub(rf'\s({WORDS})="([^"]*)"', change, node.open)

    def walk(self, node):
        if node.open and (not node.tag or ' translate="no"' in node.open):   # a comment, a script, a drawing; a list of names
            return node
        before, anchor = self.place, re.search(r'\sid="([^"]+)"', node.open)
        if anchor and node.tag not in ("input", "code", "p"):
            self.place = self.place.split("#")[0] + "#" + anchor[1]
        node.open = self.attributes(node)
        if node.tag not in ("code", "kbd", "app"):
            self.inside(node)
        self.place = before
        return node

    def inside(self, node):
        entry = re.search(r'\sdata-s="([^"]+)"', node.open)
        if entry:   # an entry of the settings page: its name is a text of the app
            name = find(find(node, "summary"), "b")
            app = Node("app", f'<app s="{entry[1]}">')
            app.kids, app.close = [name.kids[0].strip()], "</app>"
            name.kids[:1] = [app, " "] if name.kids[0].endswith(" ") else [app]
        kids, run = [], []
        for k in node.kids + [None]:
            if isinstance(k, str) or (k and k.tag in INLINE):
                run.append(k)
                continue
            kids += self.run(run, node)
            run = []
            if k:
                kids.append(self.walk(k))
        node.kids = kids

    def run(self, run, node):
        """Text and inline tags between two blocks: one sentence, or several elements with a sentence each."""
        if not run or not any(letters(html.unescape(k)) if isinstance(k, str) else k.tag == "app" for k in run):
            return [k if isinstance(k, str) else self.walk(k) for k in run]
        ends = [re.match(r"[ \t\r\n]*", str(run[0]))[0] if isinstance(run[0], str) else "", re.search(r"[ \t\r\n]*$", str(run[-1]))[0] if isinstance(run[-1], str) else ""]
        for k in run:
            self.links(k)
        new = self.get(Unit(run), self.place, node.tag)
        if new is not None:
            return [ends[0], new, ends[1]]
        if self.mark and node.open and own_words(Unit(run).text) and " lang=" not in node.open:
            node.open = re.sub(r"^<[\w-]+", lambda m: m[0] + self.mark, node.open)
        return run

    def links(self, k):
        if isinstance(k, Node) and k.tag:
            k.open = self.attributes(k)
            for x in k.kids:
                self.links(x)


def head_of(page, reader):
    """Title, description and the texts for search engines and for sharing."""
    def one(m):
        new = reader.get(Unit([m[2]]), reader.place, m[1] if m[1].startswith("<title") else "description" if "description" in m[1] else "title" if ":title" in m[1] else "alt")
        return m[0] if new is None else m[1] + (new if m[1].startswith("<title") else html.escape(html.unescape(new))) + m[3]
    page = re.sub(r"(<title>)(.*?)(</title>)", one, page)
    return re.sub(r'(<meta (?:name="description"|property="og:(?:title|description|image:alt)") content=")([^"]*)(")', one, page)


def data_of(block, reader, language, ours):
    """The structured data for search engines says the same as the page, so it uses the same sentences."""
    def text(t):
        new = reader.get(Unit([html.escape(t, False)]), reader.place, "data")
        return t if new is None else html.unescape(new)

    def go(x, key=None, kind=None):
        if isinstance(x, dict):
            return {k: go(v, k, x.get("@type")) for k, v in x.items()}
        if isinstance(x, list):
            return [go(v, key, kind) for v in x]
        if key in ("description", "featureList") or (key == "name" and kind == "ListItem"):
            return text(x)
        if key == "inLanguage":
            return language.tag
        return ours(x) if key in ("url", "item", "softwareHelp") and kind != "Organization" else x
    return json.dumps(go(json.loads(block)), ensure_ascii=False, indent=1)


def questions(body, where):
    """The questions and answers on a page, for search engines."""
    found = []
    for name, answer in re.findall(r'<details(?! class="set" id="(?!q-))[^>]*><summary>(.*?)</summary><div>(.*?)</div></details>', body, re.S):
        answer = re.sub(r'<span class="uncut">(.*?)</span>', r"\1", answer)
        answer = re.sub(r'<a class="here".*?</a>|<wbr>|</?app\b[^>]*>| (?:lang|dir)="[^"]*"', "", answer)
        answer = re.sub(r'(<a )[^>]*?href="([^"]*)"[^>]*>', lambda m: f'<a href="{urljoin(where, m[2])}">', answer)
        found.append({"@type": "Question", "name": html.unescape(re.sub(r"<[^>]+>", "", name)), "acceptedAnswer": {"@type": "Answer", "text": answer}})
    return json.dumps({"@context": "https://schema.org", "@type": "FAQPage", "mainEntity": found}, ensure_ascii=False, indent=1)


# ---- languages/de.po --------------------------------------------------------------------------------------------
Entry = collections.namedtuple("Entry", "text old")   # old: the English it was translated from, if that has changed since


def po_name(language):
    return os.path.join(HERE, "languages", language.address + ".po")


def quote(t):
    return '"' + t.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n") + '"'


def unquote(t):
    return re.sub(r"\\(.)", lambda m: "\n" if m[1] == "n" else m[1], t)


def po_read(language):
    if not os.path.isfile(po_name(language)):
        return {}
    with open(po_name(language), encoding="utf-8") as f:
        blocks = re.split(r"\n\s*\n", f.read())
    found = {}
    for block in blocks:
        parts, now = collections.defaultdict(str), None
        for line in block.split("\n"):
            m = re.match(r'(#\| msgid|msgid|msgstr)?\s*(?:#\| )?"(.*)"\s*$', line)
            if m:
                now = m[1] or now
                parts[now] += unquote(m[2])
        if parts["msgid"]:
            fuzzy = re.search(r"^#,.*\bfuzzy\b", block, re.M)
            found[parts["msgid"]] = Entry(parts["msgstr"], (parts["#| msgid"] or "?") if fuzzy else None)
    return found


KINDS = {"<title>": "Title of the page, for search engines: at most 60 letters", "title": "Title of the page, for search engines: at most 60 letters",
         "description": "For search engines: 110 to 160 letters", "alt": "Says what is in a picture", "data-alt": "Says what is in a picture",
         "data-w": "Not shown: words somebody may type to find this setting", "data-hint": "Name your own language instead of English",
         "data-version": "%1 = version, %2 = date, %3 = size", "data-all": "%1 = a number, 220 for example",
         "data-some": "%1 = how many were found, %2 = how many there are"}


def po_write(language, units, entries):
    out = [f'# The website of OpenTV in {language.name}. How to translate: docs/WEBSITE.md\n# {{Names}} in curly brackets are put in from the app: leave them as they are.\nmsgid ""\nmsgstr ""\n'
           f'"Language: {language.tag}\\n"\n"MIME-Version: 1.0\\n"\n"Content-Type: text/plain; charset=UTF-8\\n"\n"Content-Transfer-Encoding: 8bit\\n"\n']
    for text, (places, kinds) in units.items():
        e = entries.get(text, Entry("", None))
        out.append("".join(f"#. {KINDS[k]}\n" for k in sorted(kinds) if k in KINDS and k != "title") + "#: " + " ".join(places[:4]) + "\n"
                   + (f"#, fuzzy\n#| msgid {quote(e.old)}\n" if e.old else "") + f"msgid {quote(text)}\nmsgstr {quote(e.text)}\n")
    os.makedirs(os.path.dirname(po_name(language)), exist_ok=True)
    with open(po_name(language), "w", encoding="utf-8") as f:
        f.write("\n".join(out))


def sentences():
    """Every sentence of the English pages that needs a translator: text -> (places, kinds), in the order of the pages."""
    units = {}

    def get(unit, place, kind):
        if own_words(unit.text):
            places, kinds = units.setdefault(unit.text, ([], set()))
            kinds.add(kind)
            if place not in places:
                places.append(place)

    for page in PAGES:
        pour(page, ENGLISH, get, address())
    return units


def near(text, others):
    found = difflib.get_close_matches(text, others, 1, 0.6)
    return found[0] if found else None


def update():
    """Brings every language's file in line with the English pages."""
    units = sentences()
    for language in OTHERS:
        old = po_read(language)
        free, new = [t for t in old if t not in units and old[t].text], {}
        for text in units:
            if text in old:
                new[text] = old[text]
            elif free:
                was = near(text, free)
                if was:
                    new[text] = Entry(old[was].text, was)
                    free.remove(was)
        po_write(language, units, new)
        missing, changed = sum(not (t in new and new[t].text) for t in units), sum(bool(e.old) for e in new.values())
        print(f"{language.address}: {len(units)} sentences, {missing} without a translation, {changed} whose English has changed")


def gaps():
    """What isn't translated: {sentence: (place, {address: "changed" | "missing" | what is wrong with it})}"""
    units, found, english = sentences(), {}, app_texts("")
    whole = {}
    for page in PAGES:   # the sentences again, this time with their tags, to try the translations on them
        pour(page, ENGLISH, lambda unit, place, kind: whole.setdefault(unit.text, unit) and None, address())
    for language in OTHERS:
        have, words = po_read(language), Words(language, english)
        free = [t for t in have if t not in units]
        for text, (places, _) in units.items():
            e, problem = have.get(text), None
            if e and e.old:
                problem = "changed"
            elif not e or not e.text:
                problem = "changed" if free and near(text, free) else "missing"
            else:
                try:
                    whole[text].fill(e.text, words)
                    if sorted(re.findall(r"%[1-9](?!\d)", e.text)) != sorted(re.findall(r"%[1-9](?!\d)", text)):
                        problem = "%1, %2 … are not the same as in English"
                except ValueError as wrong:
                    problem = str(wrong)
            if problem:
                found.setdefault(text, (places[0], {}))[1][language.address] = problem
    return units, found


# ---- putting a page together ------------------------------------------------------------------------------------
def getter(language, english):
    """Gives the translation of a sentence, or None if there is none that fits."""
    have, words = po_read(language), Words(language, english)

    def get(unit, place, kind):
        if not own_words(unit.text):
            text = unit.text
            if text in NAMES or not unit.apps:
                return None
            if language.rtl:
                text = text.replace("→", "←")
            text = text.replace(", ", SPLIT.get(language.address, ", "))
        else:
            e = have.get(unit.text)
            if not e or not e.text or e.old:
                return None
            text = e.text
        try:
            return unit.fill(text, words)
        except ValueError:
            return None
    return get


def source(page):
    with open(os.path.join(HERE, page), encoding="utf-8") as f:
        return f.read()


def address():
    """The one place that says where the site lives: the canonical address of the first page."""
    return re.search(r'<link rel="canonical" href="([^"]+)"', source("index.html"))[1]


PERSIAN = str.maketrans("0123456789,", "۰۱۲۳۴۵۶۷۸۹٬")
# Loan words that browsers don't know: they would cut them anywhere at the end of a line, "สตรีม" into "สตรี" and "ม".
UNCUT = re.compile("โอเพนซอร์ส|สตรีมมิง|สตรีม|เพลย์ลิสต์|เราเตอร์|ซีรีส์|สมาร์ททีวี|มัลติวิว|ซับไตเติล|อินโทร|แพ็กเกจ|จูนเนอร์|แคสต์|ซีซัน|แอดออน|โปรเจกต์|คลาวด์|คิวอาร์|ไทม์ไลน์|รีลีส|ฟอรัม|(?<=ทั้ง)ทีวี|(?<=นั้น)พร้อมกัน")
WHOLE = re.compile(UNCUT.pattern + "|ผังรายการ")   # in headings
# Between Arabic letters a sign at the end of a Latin word jumps to its other side: "CH+" would read "+CH", ".m3u" "m3u.".
SIGNS = re.compile(r"(?<![A-Za-z0-9./])\.[A-Za-z][A-Za-z0-9]*(?:\.[A-Za-z0-9]+)*|(?<![A-Za-z0-9.,])(?:[A-Za-z]+://|[A-Za-z0-9]+(?:[.,][0-9]+)*[+−|×])(?![A-Za-z0-9])")
PIECES = re.compile(r"(<(script|style|code|kbd|svg)\b.*?</\2>|<[^>]+>)", re.S)


# Between names and numbers nobody has to translate, such as "Plex, Jellyfin, Emby".
COMMA = {"ar": "، ", "fa": "، ", "ja": "、", "zh": "、"}


def polish(body, language):
    """What a sentence can't know: how its script behaves on a page."""
    if language.address not in ("ar", "fa", "ja", "th", "zh"):
        return body
    out, last, end, heading = [], "", 0, False
    for m in list(PIECES.finditer(body)) + [None]:
        text = body[end: m.start() if m else len(body)]
        if language.address in COMMA and not re.search("[\u0600-\u06ff\u3040-\u30ff\u4e00-\u9fff]", text):
            text = text.replace(", ", COMMA[language.address])
        if language.address in ("ja", "zh"):
            pass
        elif language.address == "th":
            text = (WHOLE if heading else UNCUT).sub(lambda w: f'<span class="uncut">{w[0]}</span>', text)
        else:   # a list of names in Latin letters keeps its order from right to left
            text = SIGNS.sub("\u200e\\g<0>\u200e", text)
            text = re.sub(r"(^|.)(?=[،؛])", lambda c: c[1] + ("\u200f" if re.match("[A-Za-z0-9)+%\u200e]", c[1] or last) else ""), text)
        out += [text, m[0]] if m else [text]
        if m and re.match("</?h[123]", m[0]):
            heading = m[0][1] != "/"
        last, end = (text.rstrip("\n") or last)[-1:], m.end() if m else end
    return "".join(out)


def pour(page, language, get, base, versions=None):
    """One page in one language, as a text."""
    s, english = source(page), language is ENGLISH
    path = page[: -len("index.html")] if page.endswith("index.html") else page
    folder = "" if english else language.address + "/"
    reader = Reader(get, path or "start", "" if english else ' lang="en"' + (' dir="ltr"' if language.rtl else ""))

    def ours(text):   # addresses of our own pages lead to the same language; pictures are the same for all
        return re.sub(re.escape(base) + r"(?!assets/|apk\b)", base + folder, text)

    cut, end = s.index("<body"), s.index("</html>")
    head = head_of(s[:cut], reader)
    head = re.sub(r'(<script type="application/ld\+json">\n)(.*?)(\n</script>)', lambda m: m[1] + data_of(m[2], reader, language, ours) + m[3], head, flags=re.S)
    body = polish(str(reader.walk(parse(s[cut:end]))), language)
    head = head.replace(" data-questions></script>", ">\n" + questions(body, base + folder + path) + "\n</script>")
    s = re.sub(r"</?app\b[^>]*>", "", head + body + s[end:])
    if english:   # some lines are only there for a translation
        s = re.sub(r"[ \t]*<(\w+)[^>]*\sdata-translated\b[^>]*>.*?</\1>\n?", "", s, flags=re.S)
    else:
        s = s.replace(" data-translated", "")
        s = s.replace('<html lang="en"', f'<html lang="{language.tag}"' + (' dir="rtl"' if language.rtl else "") + ("" if language.barlow else ' data-letters="system"'), 1)
        s = s.replace('data-root="./"', 'data-root="../"', 1) if "/" not in page else s.replace('data-root="../"', 'data-root="../../"', 1)
        # Pictures, styles and scripts are one folder further up.
        s = re.sub(r'(="|, )(?:\./)?((?:\.\./)*)assets/', r"\1../\2assets/", s)
        s = re.sub(r'<base href="([^"]*)">', rf'<base href="\1{folder}">', s).replace('var folder = "";', f'var folder = "{folder}";')
        s = re.sub(r"(<b data-(?:downloads|stars)>)([\d,]+)", lambda m: m[1] + (m[2].translate(PERSIAN) if language.address == "fa" else m[2].replace(",", language.group)), s)
        s = s.replace("assets/site.css", "assets/site-rtl.css") if language.rtl else s
        s = re.sub(r'(<link rel="canonical" href="|<meta property="og:url" content=")' + re.escape(base), lambda m: m[0] + folder, s)

    # The same page in the other languages: for search engines, and as a menu on every page.
    up = "" if page == "404.html" else "../" * page.count("/")
    up += "" if english else "../"
    if page != "404.html":
        others = "".join(f'<link rel="alternate" hreflang="{x.tag}" href="{base}{"" if x is ENGLISH else x.address + "/"}{path}">\n' for x in LANGUAGES)
        s = re.sub(r'(<link rel="canonical"[^>]*>\n)', lambda m: m[1] + others + f'<link rel="alternate" hreflang="x-default" href="{base}{path}">\n', s, 1)
    to = "" if page == "404.html" else path
    rows = "".join(f'\n        <li><a href="{up or "./"}{"" if x is ENGLISH else x.address + "/"}{to}" lang="{x.tag}" hreflang="{x.tag}"{hint(x)}{" aria-current=" + chr(34) + "true" + chr(34) if x is language else ""}>{x.name}</a></li>' for x in LANGUAGES)
    s = re.sub(r'(<div class="langs"[^>]*?)\sdata-hint="[^"]*"([^>]*>)</div>',
               lambda m: f'{m[1]}{m[2]}\n      <details>\n        <summary>{GLOBE}<span>{language.name}</span></summary>\n        <ul>{rows}\n        </ul>\n      </details>\n    </div>', s, 1)
    for name, version in (versions or {}).items():
        s = re.sub(rf"(assets/{re.escape(name)})(\?v=\w+)?\"", rf'\g<1>?v={version}"', s)
    return s


GLOBE = '<svg viewBox="0 0 24 24" aria-hidden="true"><g fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="4" ry="9"/><path d="M3.6 9h16.8M3.6 15h16.8"/></g></svg>'
HINTS = {}


def hint(language):
    """“Read this page in English”, in the language it leads to. The script offers it to those who have that language."""
    if language.address not in HINTS:
        text = re.search(r'\sdata-hint="([^"]*)"', source("index.html"))[1]
        e = Entry(text, None) if language is ENGLISH else po_read(language).get(html.unescape(text))
        HINTS[language.address] = f' data-hint="{html.escape(e.text)}"' if e and e.text and not e.old else ""
    return HINTS[language.address]


def mirror(css):
    """site.css for a language that is written from right to left: left becomes right, and the other way round."""
    swap = {"left": "right", "right": "left"}
    css = re.sub(r"(?<![\w-])(left|right)(?=\s*:)|(?<=-)(left|right)(?=[\s:;-])|(?<=[\s:])(left|right)(?=\s*[;}])", lambda m: swap[m[1] or m[2] or m[3]], css)

    def four(m):   # top right bottom left
        v = re.findall(r"[^\s()]+(?:\([^()]*(?:\([^()]*\)[^()]*)*\))?", m[2])
        return m[0] if len(v) != 4 else f"{m[1]}{v[0]} {v[3]} {v[2]} {v[1]}{m[3]}"

    def corners(m):
        v = m[2].split()
        return m[0] if len(v) != 4 else f"{m[1]}{v[1]} {v[0]} {v[3]} {v[2]}{m[3]}"
    css = re.sub(r"((?:margin|padding|border-width):\s*)([^;}]+?)(\s*[;}])", four, css)
    css = re.sub(r"(border-radius:\s*)([^;}]+?)(\s*[;}])", corners, css)
    return re.sub(r"rotate\((-?)(\d)", lambda m: "rotate(" + ("" if m[1] else "-") + m[2], css)


def build(out):
    """Writes the whole website into a folder: everything in docs/, and every page in every language."""
    if os.path.isdir(out):
        shutil.rmtree(out)
    shutil.copytree(HERE, out, ignore=shutil.ignore_patterns("languages", "*.py", "__pycache__", ".DS_Store"))
    with open(os.path.join(HERE, "assets", "site.css"), encoding="utf-8") as f:
        style = f.read()
    with open(os.path.join(out, "assets", "site-rtl.css"), "w", encoding="utf-8") as f:
        f.write(mirror(style))
    versions = {}   # browsers keep styles for ten minutes; with a new address nobody sees a new page in the old ones
    for name in ("site.css", "site-rtl.css", "site.js"):
        with open(os.path.join(out, "assets", name), "rb") as f:
            versions[name] = hashlib.sha256(f.read()).hexdigest()[:8]
    english, base, listed = app_texts(""), address(), []
    HINTS.clear()
    for language in LANGUAGES:
        get = (lambda unit, place, kind: None) if language is ENGLISH else getter(language, english)
        for page in PAGES:
            name = os.path.join(out, "" if language is ENGLISH else language.address, page)
            os.makedirs(os.path.dirname(name), exist_ok=True)
            with open(name, "w", encoding="utf-8") as f:
                f.write(pour(page, language, get, base, versions))
            if page != "404.html":
                listed.append(base + ("" if language is ENGLISH else language.address + "/") + page[: -len("index.html")])
    with open(os.path.join(out, "sitemap.xml"), "w", encoding="utf-8") as f:
        f.write('<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n' + "".join(f"  <url><loc>{x}</loc></url>\n" for x in listed) + "</urlset>\n")
    with open(os.path.join(out, "apk", "index.html"), encoding="utf-8") as f:
        short = f.read()
    with open(os.path.join(out, "apk", "index.html"), "w", encoding="utf-8") as f:
        f.write(short.replace('assets/site.css"', f'assets/site.css?v={versions["site.css"]}"'))
    return len(listed) + len(LANGUAGES)
