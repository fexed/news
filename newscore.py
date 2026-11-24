#!/usr/bin/env python3
"""Shared fetch/parse core: gathers headlines from RSS/Atom feeds and brutalist.report and returns JSON.

Pure stdlib, no terminal code, so it runs unchanged on desktop (news.py) and Android (Chaquopy).

Usage: newscore.py [-t TOPIC] [-a] [-s SINCE] [-g TEXT] [--no-cache] > feed.json
"""
import argparse
import hashlib
import html
import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from html.parser import HTMLParser

SCHEMA_VERSION = 1
BASE = "https://brutalist.report"
BRUTALIST_SOURCES = ["hn", "verge", "arstechnica", "register", "engadget", "techradar"]
BRUTALIST_COLORS = {
    "hacker news": 208,
    "the verge": 99,
    "arstechnica": 202,
    "the register": 160,
    "engadget": 45,
    "techradar": 33,
}

# id, label, color (ansi 256, a hint for renderers), on by default
TOPICS = [
    ("ai", "AI", 213, True),
    ("tech", "Tech", 75, True),
    ("space", "Space", 221, True),
    ("apod", "APOD", 220, False),
    ("gaming", "Gaming", 141, False),
    ("world", "World", 114, False),
    ("finance", "Finance", 46, False),
    ("local", "Local", 208, False),
]

# (name, topic id, feed url, ansi 256 color)
FEEDS = [
    ("TechCrunch AI", "ai", "https://techcrunch.com/category/artificial-intelligence/feed/", 40),
    ("MIT Tech Review", "ai", "https://www.technologyreview.com/topic/artificial-intelligence/feed", 168),
    ("Hugging Face", "ai", "https://huggingface.co/blog/feed.xml", 220),
    ("DeepMind", "ai", "https://deepmind.google/blog/rss.xml", 39),
    ("OpenAI", "ai", "https://openai.com/news/rss.xml", 78),
    ("Guardian AI", "ai", "https://www.theguardian.com/technology/artificialintelligenceai/rss", 25),
    ("MarkTechPost", "ai", "https://www.marktechpost.com/feed/", 172),
    ("Gizmodo", "tech", "https://gizmodo.com/rss", 203),
    ("404 Media", "tech", "https://www.404media.co/rss/", 196),
    ("Digital Foundry", "tech", "https://www.digitalfoundry.net/feed", 33),
    ("SpaceNews", "space", "https://spacenews.com/feed/", 33),
    ("Space.com", "space", "https://www.space.com/feeds/all", 214),
    ("NASA", "space", "https://www.nasa.gov/feed/", 160),
    ("Spaceflight Now", "space", "https://spaceflightnow.com/feed/", 117),
    ("NASASpaceflight", "space", "https://www.nasaspaceflight.com/feed/", 208),
    ("Universe Today", "space", "https://www.universetoday.com/feed", 141),
    ("Phys.org", "space", "https://phys.org/rss-feed/space-news/", 110),
    ("NASA APOD", "apod", "https://science.nasa.gov/feed/apod-basic/", 220),
    ("BBC World", "world", "https://feeds.bbci.co.uk/news/world/rss.xml", 196),
    ("Al Jazeera", "world", "https://www.aljazeera.com/xml/rss/all.xml", 214),
    ("Guardian World", "world", "https://www.theguardian.com/world/rss", 25),
    ("NPR World", "world", "https://feeds.npr.org/1004/rss.xml", 167),
    ("France 24", "world", "https://www.france24.com/en/rss", 39),
    ("DW", "world", "https://rss.dw.com/rdf/rss-en-world", 33),
    ("Japan Times", "world", "https://www.japantimes.co.jp/feed/", 197),
    ("CNBC", "finance", "https://www.cnbc.com/id/10000664/device/rss/rss.html", 39),
    ("MarketWatch", "finance", "https://feeds.content.dowjones.io/public/rss/mw_topstories", 34),
    ("WSJ Markets", "finance", "https://feeds.a.dj.com/rss/RSSMarketsMain.xml", 231),
    ("Bloomberg", "finance", "https://feeds.bloomberg.com/markets/news.rss", 141),
    ("FT", "finance", "https://www.ft.com/rss/home", 217),
    ("CoinDesk", "finance", "https://www.coindesk.com/arc/outboundfeeds/rss/", 178),
    ("Cointelegraph", "finance", "https://cointelegraph.com/rss", 220),
    ("Federal Reserve", "finance", "https://www.federalreserve.gov/feeds/press_all.xml", 28),
    ("PC Gamer", "gaming", "https://www.pcgamer.com/rss/", 141),
    ("Eurogamer", "gaming", "https://www.eurogamer.net/feed", 177),
    ("Rock Paper Shotgun", "gaming", "https://www.rockpapershotgun.com/feed", 203),
    ("Kotaku", "gaming", "https://kotaku.com/rss", 171),
    ("VGC", "gaming", "https://www.videogameschronicle.com/feed/", 135),
    ("GamesIndustry.biz", "gaming", "https://www.gamesindustry.biz/feed", 105),
    ("Nintendo Life", "gaming", "https://www.nintendolife.com/feeds/latest", 196),
    ("Gematsu", "gaming", "https://www.gematsu.com/feed", 147),
    ("IGN", "gaming", "https://feeds.ign.com/ign/news", 160),
    ("Game Developer", "gaming", "https://www.gamedeveloper.com/rss.xml", 99),
    ("Lucca in Diretta", "local", "https://www.luccaindiretta.it/feed/", 208),
    ("ANSA Toscana", "local", "https://www.ansa.it/toscana/notizie/toscana_rss.xml", 202),
    ("ANSA", "local", "https://www.ansa.it/sito/notizie/topnews/topnews_rss.xml", 196),
    ("Punto Informatico", "local", "https://www.punto-informatico.it/feed/", 214),
    ("Repubblica", "local", "https://www.repubblica.it/rss/homepage/rss2.0.xml", 160),
]
# Capture the shared World feeds before adding Fexed-only sources.
CHIARA_SHARED_WORLD_FEEDS = [feed for feed in FEEDS if feed[1] == "world"]
FEEDS.extend([
    ("The Conversation Science + Tech", "tech", "https://theconversation.com/uk/technology/articles.atom", 168),
    ("The Conversation World", "world", "https://theconversation.com/uk/world/articles.atom", 114),
    ("ESA Space News", "space", "https://www.esa.int/rss/latest-news-homepage.rss", 221),
    ("European Central Bank", "finance", "https://www.ecb.europa.eu/rss/press.xml", 46),
])
CHIARA_TOPICS = [
    ("world", "World", 114, True),
    ("nature", "Nature", 72, True),
    ("botany", "Botany", 112, True),
    ("animals", "Animals", 150, True),
    ("veterinary", "Veterinary Medicine", 208, True),
    ("chemistry", "Chemistry & Biochemistry", 45, True),
]
CHIARA_FEEDS = CHIARA_SHARED_WORLD_FEEDS + [
    ("Mongabay Environment", "nature", "https://news.mongabay.com/feed/?post_type=post&feedtype=bulletpoints&topic=environment", 34),
    ("ScienceDaily Environment", "nature", "https://www.sciencedaily.com/rss/top/environment.xml", 45),
    ("Botany One", "botany", "https://www.botany.one/rss/", 112),
    ("ScienceDaily Botany", "botany", "https://www.sciencedaily.com/rss/plants_animals/botany.xml", 34),
    ("Mongabay Wildlife", "animals", "https://news.mongabay.com/feed/?post_type=post&feedtype=bulletpoints&list=wildlife", 28),
    ("ScienceDaily Wild Animals", "animals", "https://www.sciencedaily.com/rss/plants_animals/wild_animals.xml", 141),
    ("AVMA News", "veterinary", "https://www.avma.org/avma-news.xml", 39),
    ("Veterinary Practice News", "veterinary", "https://www.veterinarypracticenews.com/feed/", 177),
    ("Chemistry World", "chemistry", "https://www.chemistryworld.com/409.rss", 45),
    ("C&EN Biological Chemistry", "chemistry", "https://cen.acs.org/feeds/rss/topic/biologicalChemistry.xml", 33),
    ("ScienceDaily Biochemistry", "chemistry", "https://www.sciencedaily.com/rss/plants_animals/biochemistry.xml", 110),
    ("Frontiers in Ecology and Evolution", "nature", "https://www.frontiersin.org/journals/ecology-and-evolution/rss", 72),
    ("Frontiers in Plant Science", "botany", "https://www.frontiersin.org/journals/plant-science/rss", 112),
    ("Frontiers in Animal Science", "animals", "https://www.frontiersin.org/journals/animal-science/rss", 150),
    ("Frontiers in Veterinary Science", "veterinary", "https://www.frontiersin.org/journals/veterinary-science/rss", 208),
    ("Frontiers in Chemistry", "chemistry", "https://www.frontiersin.org/journals/chemistry/rss", 45),
    ("Frontiers in Molecular Biosciences", "chemistry", "https://www.frontiersin.org/journals/molecular-biosciences/rss", 45),
]
PROFILES = {
    "fexed": (TOPICS, FEEDS, BRUTALIST_SOURCES),
    "chiara": (CHIARA_TOPICS, CHIARA_FEEDS, []),
}
PER_FEED = 25
CACHE_TTL = 300  # seconds a cached response is reused without touching the network
SPONSORED = re.compile(r"sponsor|advertorial|paid (post|content)", re.I)
SPAM = re.compile(r"promo code|coupon|discount code|\bdeals?\b", re.I)
APOS = str.maketrans({c: "'" for c in "`´‘’‛′ʼ"})


class Fetcher:
    """HTTP GET with an optional disk cache (TTL, then ETag/Last-Modified revalidation) and a byte counter."""

    def __init__(self, cache_dir=None, timeout=15, ttl=CACHE_TTL):
        self.cache_dir, self.timeout, self.ttl = cache_dir, timeout, ttl
        self.bytes = 0
        self.ok = self.failed = 0
        self._lock = threading.Lock()

    def get(self, url):
        """Return the response body, or None on any network error."""
        try:
            body = self._get(url)
        except (OSError, ValueError):
            body = None
        with self._lock:
            if body is None:
                self.failed += 1
            else:
                self.ok += 1
        return body

    def _get(self, url):
        base = os.path.join(self.cache_dir, hashlib.sha1(url.encode()).hexdigest()) if self.cache_dir else None
        meta = data = None
        if base and os.path.exists(base + ".json"):
            try:
                with open(base + ".json") as f:
                    meta = json.load(f)
                with open(base, "rb") as f:
                    data = f.read()
            except (OSError, ValueError):
                meta = data = None
        if data is not None and time.time() - meta["time"] < self.ttl:
            return data
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
        if data is not None:
            for header, key in (("If-None-Match", "etag"), ("If-Modified-Since", "modified")):
                if meta.get(key):
                    req.add_header(header, meta[key])
        try:
            resp = urllib.request.urlopen(req, timeout=self.timeout)
            body, headers = resp.read(), resp.headers
        except urllib.error.HTTPError as e:
            if e.code != 304 or data is None:
                raise
            body, headers = data, {"ETag": meta.get("etag"), "Last-Modified": meta.get("modified")}
        else:
            with self._lock:
                self.bytes += len(body)
        if base:
            os.makedirs(self.cache_dir, exist_ok=True)
            with open(base, "wb") as f:
                f.write(body)
            with open(base + ".json", "w") as f:
                json.dump({"time": time.time(), "etag": headers.get("ETag"), "modified": headers.get("Last-Modified")}, f)
        return body


def text(el):
    return html.unescape(" ".join("".join(el.itertext()).split())) if el is not None else ""


def parse_date(s):
    if not s:
        return None
    try:
        d = parsedate_to_datetime(s)
    except (TypeError, ValueError):
        try:
            d = datetime.fromisoformat(s.strip().replace("Z", "+00:00"))
        except ValueError:
            return None
    return d if d.tzinfo else d.replace(tzinfo=timezone.utc)


def iso(d):
    return d.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def age_minutes(age):
    """'90m', '6h', '2d' -> minutes, or None if it doesn't look like an age."""
    m = re.fullmatch(r"(\d+)\s*([mhd])", age or "")
    return int(m.group(1)) * {"m": 1, "h": 60, "d": 1440}[m.group(2)] if m else None


def norm_url(url):
    u = re.sub(r"^https?://(www\.)?", "", url.split("#")[0].split("?")[0])
    return u.rstrip("/").lower()


def make_item(date, source, color, topic, tag, title, url, origin, description=None):
    item = {
        "id": hashlib.sha1(norm_url(url).encode()).hexdigest()[:16],
        "title": title.translate(APOS),
        "url": url,
        "source": source,
        "source_color": color,
        "topic": topic,
        "tag": tag,
        "published": iso(date),
        "origin": origin,
    }
    if description:
        item["description"] = description
    return item


def parse_feed(xml_bytes, name, topic, color, topics=TOPICS):
    """Parse an RSS 2.0 / RSS 1.0 / Atom document into items. The tag is the entry's first usable category."""
    try:
        root = ET.fromstring(xml_bytes)
    except ET.ParseError:
        return []
    label = next(t[1] for t in topics if t[0] == topic)
    out = []
    for it in root.iter():
        if it.tag.rsplit("}", 1)[-1] not in ("item", "entry"):
            continue
        kids, cats = {}, []
        for c in it:
            t = c.tag.rsplit("}", 1)[-1]
            if t == "category":
                cats.append(c.get("term") or text(c))
            elif t == "link" and c.get("rel") in (None, "alternate"):
                kids.setdefault("link", c.get("href") or text(c))
            else:
                kids.setdefault(t, c)
        title = text(kids["title"]) if "title" in kids else ""
        href = kids.get("link")
        href = href if isinstance(href, str) else text(href)
        d_el = next((v for k, v in kids.items() if k.lower() in ("pubdate", "published", "updated", "date")), None)
        description_el = next(
            (v for k, v in kids.items() if k.lower() in ("description", "summary", "content", "encoded")),
            None,
        )
        date = parse_date(text(d_el))
        description = text(description_el)[:4000] if description_el is not None else ""
        if any(SPONSORED.search(c or "") for c in cats) or SPONSORED.match(title) or "/sponsored" in href.lower():
            continue
        if title and href and date and not SPAM.search(title):
            tags = [c for c in cats if c and len(c) <= 20 and c.lower() not in ("uncategorized", "news")]
            out.append(
                make_item(
                    date,
                    name,
                    color,
                    topic,
                    tags[0] if tags else label,
                    title,
                    href,
                    "rss",
                    description=description or None,
                )
            )
    out.sort(key=lambda i: i["published"], reverse=True)
    return out[:PER_FEED]


class Parser(HTMLParser):
    """Scrapes brutalist.report source pages: <h3><a>Source</a></h3> then <li><a>Title</a> [age]</li>."""

    def __init__(self):
        super().__init__()
        self.sources = []  # [(name, url, [[title, url, age]])]
        self.in_h3 = self.in_li = self.in_a = False
        self.href = None
        self.buf = ""

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "h3":
            self.in_h3 = True
        elif tag == "li":
            self.in_li = True
        elif tag == "a":
            self.in_a, self.href, self.buf = True, a.get("href", ""), ""

    def handle_endtag(self, tag):
        if tag == "a" and self.in_a:
            self.in_a = False
            t = " ".join(self.buf.split())
            if self.in_h3:
                self.sources.append((t, self.href, []))
            elif self.in_li and self.sources and self.href and not t.startswith("["):
                self.sources[-1][2].append([t, self.href, ""])
        elif tag == "h3":
            self.in_h3 = False
        elif tag == "li":
            self.in_li = False

    def handle_data(self, data):
        if self.in_a:
            self.buf += data
        elif self.in_li and self.sources and self.sources[-1][2]:
            m = re.search(r"\[([^\]]+)\]", data)
            if m and not self.sources[-1][2][-1][2]:
                self.sources[-1][2][-1][2] = m.group(1)


def parse_brutalist(page_html, now=None):
    """Brutalist only gives a rounded age ('3h'), so the published time is approximate."""
    now = now or datetime.now(timezone.utc)
    p = Parser()
    p.feed(page_html)
    out = []
    for name, _, items in p.sources:
        for title, url, age in items:
            mins = age_minutes(age)
            if mins is None or SPAM.search(title) or SPONSORED.match(title) or "sponsored" in url.lower():
                continue
            url = BASE + url if url.startswith("/") else url
            color = BRUTALIST_COLORS.get(name.lower())
            out.append(make_item(now - timedelta(minutes=mins), name, color, "tech", "Tech", title, url, "brutalist"))
    return out


def fetch_feed(fetcher, feed, topics=TOPICS):
    name, topic, url, color = feed
    body = fetcher.get(url)
    return parse_feed(body, name, topic, color, topics) if body else []


def fetch_brutalist(fetcher, source):
    body = fetcher.get(f"{BASE}/source/{source}")
    return parse_brutalist(body.decode("utf-8", "replace")) if body else []


def collect(topics=None, include_all=False, since_minutes=7 * 1440, grep=None, fetcher=None, profile="fexed"):
    """Fetch, filter, dedupe and sort headlines. Returns a JSON-serializable dict (schema version 1).

    topics: list of topic ids (default: the default-on topics); include_all adds the opt-in ones.
    profile selects the topic and source configuration; defaults to the terminal's Fexed profile.
    """
    try:
        profile_topics, profile_feeds, brutalist_sources = PROFILES[profile]
    except KeyError:
        raise ValueError(f"unknown profile: {profile}") from None

    fetcher = fetcher or Fetcher()
    selected = set(topics) if topics else {t[0] for t in profile_topics if include_all or t[3]}
    feeds = [f for f in profile_feeds if f[1] in selected]
    selected_brutalist_sources = brutalist_sources if "tech" in selected else []
    t0 = time.monotonic()
    with ThreadPoolExecutor(max(1, len(feeds) + len(selected_brutalist_sources))) as ex:
        jobs = [ex.submit(fetch_feed, fetcher, f, profile_topics) for f in feeds]
        jobs += [ex.submit(fetch_brutalist, fetcher, s) for s in selected_brutalist_sources]
        entries = [e for j in jobs for e in j.result()]
    fetch_seconds = time.monotonic() - t0

    # RSS entries come first, so on duplicates their exact date and tag win over brutalist's
    seen, items = set(), []
    for e in entries:
        keys = {norm_url(e["url"]), "t:" + re.sub(r"\W+", "", e["title"].lower())}
        if not keys & seen:
            seen |= keys
            items.append(e)
    items.sort(key=lambda i: i["published"], reverse=True)
    cutoff = iso(datetime.now(timezone.utc) - timedelta(minutes=since_minutes))
    items = [i for i in items if i["published"] >= cutoff]
    if grep:
        query = grep.lower()
        items = [i for i in items if query in i["title"].lower() or query in i["source"].lower()]
    return {
        "version": SCHEMA_VERSION,
        "generated_at": iso(datetime.now(timezone.utc)),
        "stats": {
            "fetch_seconds": round(fetch_seconds, 2),
            "bytes": fetcher.bytes,
            "sources_ok": fetcher.ok,
            "sources_failed": fetcher.failed,
        },
        "topics": [{"id": i, "label": l, "color": c, "default": d, "selected": i in selected} for i, l, c, d in profile_topics],
        "items": items,
    }


def collect_json(topic=None, include_all=False, since="7d", grep=None, cache_dir=None, force=False, profile="fexed"):
    """Entry point for Android (Chaquopy): plain-string arguments in, JSON string out.
    force skips the TTL and revalidates every feed (ETag/Last-Modified still save bandwidth).
    profile selects the feed configuration; defaults to Fexed for the terminal."""
    minutes = age_minutes(since)
    if minutes is None:
        raise ValueError("since must look like 90m, 6h or 2d")
    data = collect(
        [topic] if topic else None,
        include_all,
        minutes,
        grep or None,
        Fetcher(cache_dir, ttl=0 if force else CACHE_TTL),
        profile,
    )
    return json.dumps(data, ensure_ascii=False)


def main():
    ap = argparse.ArgumentParser(description="Print the merged headline feed as JSON.")
    ap.add_argument("-t", "--topic", choices=[t[0] for t in TOPICS], help="only this topic")
    ap.add_argument("-a", "--all", action="store_true", help="include opt-in topics (gaming, world, finance, local)")
    ap.add_argument("-s", "--since", default="7d", help="only headlines newer than this, e.g. 90m, 6h, 2d (default: 7d)")
    ap.add_argument("-g", "--grep", help="only headlines containing this text (case-insensitive)")
    ap.add_argument("-r", "--refresh", action="store_true", help="skip the cache TTL and revalidate every feed")
    ap.add_argument("--no-cache", action="store_true", help="ignore and don't write the response cache")
    args = ap.parse_args()
    if age_minutes(args.since) is None:
        ap.error("--since must look like 90m, 6h or 2d")
    cache = None if args.no_cache else os.path.expanduser("~/.cache/news.py")
    print(collect_json(args.topic, args.all, args.since, args.grep, cache, args.refresh))


if __name__ == "__main__":
    main()
