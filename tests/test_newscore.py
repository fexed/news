import json
import os
import sys
import unittest
from datetime import datetime, timedelta, timezone

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import newscore  # noqa: E402

FIX = os.path.join(os.path.dirname(__file__), "fixtures")


def fixture(name):
    with open(os.path.join(FIX, name), "rb") as f:
        return f.read()


class FakeFetcher:
    """Serves canned responses by URL substring; no network."""

    def __init__(self, routes):
        self.routes, self.bytes, self.ok, self.failed = routes, 0, 0, 0

    def get(self, url):
        for key, body in self.routes.items():
            if key in url:
                self.ok += 1
                return body
        self.failed += 1
        return None


class ParseFeedTests(unittest.TestCase):
    def test_rss_filters_and_tags(self):
        items = newscore.parse_feed(fixture("rss.xml"), "Src", "space", 33)
        self.assertEqual([i["title"] for i in items], ["Plain story"])
        self.assertEqual(items[0]["tag"], "Space Exploration")  # skips 'Uncategorized'
        self.assertEqual(items[0]["published"], "2026-11-05T09:00:00Z")

    def test_atom_dates_tags_and_apostrophes(self):
        items = newscore.parse_feed(fixture("atom.xml"), "Src", "tech", 1)
        self.assertEqual(len(items), 1)  # the "Sponsored:" entry is dropped
        self.assertEqual(items[0]["title"], "Atom story with 'curly' quotes")
        self.assertEqual(items[0]["tag"], "Gaming")
        self.assertEqual(items[0]["published"], "2026-11-05T09:00:00Z")  # +01:00 converted to UTC

    def test_default_tag_is_topic_label_and_bad_xml_is_empty(self):
        rss = b"<rss><channel><item><title>T</title><link>https://x.io/t</link><pubDate>Thu, 05 Nov 2026 09:00:00 +0000</pubDate></item></channel></rss>"
        self.assertEqual(newscore.parse_feed(rss, "S", "ai", 1)[0]["tag"], "AI")
        self.assertEqual(newscore.parse_feed(b"not xml", "S", "ai", 1), [])

    def test_rss_description_is_preserved_as_an_excerpt(self):
        rss = b"""<rss><channel><item>
            <title>Story</title>
            <link>https://www.france24.com/en/story</link>
            <pubDate>Thu, 05 Nov 2026 09:00:00 +0000</pubDate>
            <description><![CDATA[<p>A publisher <b>excerpt</b> &amp; details.</p>]]></description>
        </item></channel></rss>"""

        items = newscore.parse_feed(rss, "France 24", "world", 39)

        self.assertEqual(items[0]["description"], "<p>A publisher <b>excerpt</b> & details.</p>")

    def test_lowercase_pubdate_from_publisher_rss(self):
        rss = b"""<rss><channel><item>
            <title>Plant research article</title>
            <link>https://www.frontiersin.org/articles/10.3389/fpls.2026.1</link>
            <pubdate>Thu, 05 Nov 2026 09:00:00 +0000</pubdate>
            <category>Original Research</category>
        </item></channel></rss>"""
        items = newscore.parse_feed(
            rss,
            "Frontiers in Plant Science",
            "botany",
            112,
            topics=newscore.CHIARA_TOPICS,
        )

        self.assertEqual(len(items), 1)
        self.assertEqual(items[0]["topic"], "botany")
        self.assertEqual(items[0]["tag"], "Original Research")
        self.assertEqual(items[0]["published"], "2026-11-05T09:00:00Z")


class ParseBrutalistTests(unittest.TestCase):
    def test_items_ages_and_urls(self):
        now = datetime(2026, 11, 5, 12, 0, tzinfo=timezone.utc)
        items = newscore.parse_brutalist(fixture("brutalist.html").decode(), now)
        self.assertEqual([i["title"] for i in items], ["First story", "Second story"])
        self.assertEqual(items[0]["published"], "2026-11-05T09:00:00Z")
        self.assertEqual(items[1]["url"], "https://brutalist.report/local/two")
        self.assertEqual(items[0]["origin"], "brutalist")
        self.assertEqual(items[0]["source_color"], 208)


class CollectTests(unittest.TestCase):
    def rss(self, *entries):
        now = datetime.now(timezone.utc)
        body = "".join(
            f"<item><title>{t}</title><link>{u}</link><pubDate>{(now - timedelta(minutes=m)).strftime('%a, %d %b %Y %H:%M:%S +0000')}</pubDate></item>"
            for t, u, m in entries
        )
        return f"<rss><channel>{body}</channel></rss>".encode()

    def collect(self, routes, **kw):
        return newscore.collect(fetcher=FakeFetcher(routes), **kw)

    def test_schema_dedupe_sort_and_since(self):
        routes = {
            "techcrunch.com": self.rss(("Old", "https://a.io/old", 60 * 24 * 9), ("Newer", "https://a.io/n", 10)),
            "huggingface.co": self.rss(("Newest", "https://b.io/x", 5), ("Newer dup", "https://www.a.io/n/?utm=1", 20)),
        }
        data = self.collect(routes, topics=["ai"])
        self.assertEqual(data["version"], 1)
        self.assertEqual([i["title"] for i in data["items"]], ["Newest", "Newer"])  # 9d item cut, duplicate url dropped
        self.assertEqual({t["id"] for t in data["topics"] if t["selected"]}, {"ai"})
        self.assertEqual(data["items"][0].keys(), {"id", "title", "url", "source", "source_color", "topic", "tag", "published", "origin"})
        self.assertGreater(data["stats"]["sources_failed"], 0)  # unrouted feeds count as failed

    def test_rss_wins_over_brutalist_duplicate(self):
        page = '<h3><a href="/s">The Verge</a></h3><ul><li><a href="https://v.io/story">Same story</a> [2h]</li></ul>'
        routes = {"gizmodo.com": self.rss(("Same story", "https://v.io/story", 30)), "brutalist.report": page.encode()}
        data = self.collect(routes, topics=["tech"])
        self.assertEqual([(i["origin"], i["title"]) for i in data["items"]], [("rss", "Same story")])

    def test_opt_in_topics_only_with_all_or_explicit(self):
        selected = lambda d: {t["id"] for t in d["topics"] if t["selected"]}  # noqa: E731
        self.assertEqual(selected(self.collect({})), {"ai", "tech", "space"})
        self.assertEqual(selected(self.collect({}, include_all=True)), {t[0] for t in newscore.TOPICS})
        self.assertEqual(selected(self.collect({}, topics=["world"])), {"world"})

    def test_chiara_profile_uses_its_topics_and_sources(self):
        class RecordingFetcher(FakeFetcher):
            def __init__(self):
                super().__init__({})
                self.urls = []

            def get(self, url):
                self.urls.append(url)
                return super().get(url)

        fetcher = RecordingFetcher()
        data = newscore.collect(fetcher=fetcher, profile="chiara")

        self.assertEqual([topic["id"] for topic in data["topics"]], [
            "world", "nature", "botany", "animals", "veterinary", "chemistry",
        ])
        self.assertTrue(all(topic["default"] and topic["selected"] for topic in data["topics"]))
        self.assertEqual(fetcher.urls, [feed[2] for feed in newscore.CHIARA_FEEDS])
        self.assertEqual(len(fetcher.urls), 24)
        self.assertEqual(data["stats"]["sources_failed"], 24)

    def test_chiara_scientific_feeds_are_publisher_journals_only(self):
        expected = [
            ("Frontiers in Ecology and Evolution", "nature", "https://www.frontiersin.org/journals/ecology-and-evolution/rss", 72),
            ("Frontiers in Plant Science", "botany", "https://www.frontiersin.org/journals/plant-science/rss", 112),
            ("Frontiers in Animal Science", "animals", "https://www.frontiersin.org/journals/animal-science/rss", 150),
            ("Frontiers in Veterinary Science", "veterinary", "https://www.frontiersin.org/journals/veterinary-science/rss", 208),
            ("Frontiers in Chemistry", "chemistry", "https://www.frontiersin.org/journals/chemistry/rss", 45),
            ("Frontiers in Molecular Biosciences", "chemistry", "https://www.frontiersin.org/journals/molecular-biosciences/rss", 45),
        ]
        configured = [feed for feed in newscore.CHIARA_FEEDS if feed[0].startswith("Frontiers in ")]

        self.assertEqual(configured, expected)
        self.assertTrue(all(feed not in newscore.FEEDS for feed in expected))

    def test_unknown_profile_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "unknown profile"):
            newscore.collect(profile="unknown")

    def test_collect_json_uses_requested_profile_and_fexed_default(self):
        from unittest.mock import patch

        with patch.object(newscore, "Fetcher", return_value=FakeFetcher({})):
            fexed = json.loads(newscore.collect_json())
            chiara = json.loads(newscore.collect_json(profile="chiara"))

        self.assertEqual([topic["id"] for topic in fexed["topics"]], [topic[0] for topic in newscore.TOPICS])
        self.assertEqual(
            [topic["id"] for topic in chiara["topics"]],
            ["world", "nature", "botany", "animals", "veterinary", "chemistry"],
        )
        self.assertEqual({topic["id"] for topic in fexed["topics"] if topic["selected"]}, {"ai", "tech", "space"})
        self.assertEqual(
            {topic["id"] for topic in chiara["topics"] if topic["selected"]},
            {"world", "nature", "botany", "animals", "veterinary", "chemistry"},
        )

    def test_apod_is_opt_in_and_uses_nasa_apod_only(self):
        apod_feeds = [feed for feed in newscore.FEEDS if feed[1] == "apod"]
        self.assertEqual([(feed[0], feed[2]) for feed in apod_feeds], [
            ("NASA APOD", "https://science.nasa.gov/feed/apod-basic/"),
        ])
        routes = {"science.nasa.gov": self.rss(("APOD story", "https://science.nasa.gov/apod/2026/11/06", 5))}
        data = self.collect(routes, topics=["apod"])
        self.assertEqual([(item["source"], item["tag"]) for item in data["items"]], [("NASA APOD", "APOD")])

    def test_digital_foundry_is_a_fexed_tech_source_only(self):
        source = ("Digital Foundry", "tech", "https://www.digitalfoundry.net/feed", 33)
        self.assertIn(source, newscore.FEEDS)
        self.assertNotIn(source, newscore.CHIARA_FEEDS)

    def test_new_fexed_sources_are_topic_mapped_and_excluded_from_chiara(self):
        sources = [
            ("The Conversation Science + Tech", "tech", "https://theconversation.com/uk/technology/articles.atom", 168),
            ("The Conversation World", "world", "https://theconversation.com/uk/world/articles.atom", 114),
            ("ESA Space News", "space", "https://www.esa.int/rss/latest-news-homepage.rss", 221),
            ("European Central Bank", "finance", "https://www.ecb.europa.eu/rss/press.xml", 46),
        ]

        for source in sources:
            with self.subTest(source=source[0]):
                self.assertIn(source, newscore.FEEDS)
                self.assertNotIn(source, newscore.CHIARA_FEEDS)

    def test_grep_is_case_insensitive(self):
        routes = {"spacenews.com": self.rss(("NASA launches probe", "https://s.io/1", 5), ("Other", "https://s.io/2", 6))}
        by_title = self.collect(routes, topics=["space"], grep="nasa")
        by_source = self.collect(routes, topics=["space"], grep="SPACENEWS")
        self.assertEqual([i["title"] for i in by_title["items"]], ["NASA launches probe"])
        self.assertEqual([i["title"] for i in by_source["items"]], ["NASA launches probe", "Other"])

    def test_collect_json_validates_since_and_is_valid_json(self):
        with self.assertRaises(ValueError):
            newscore.collect_json(since="soon")
        self.assertEqual(newscore.age_minutes("2d"), 2880)
        self.assertIsNone(newscore.age_minutes("xx"))
        json.loads(json.dumps(self.collect({}, topics=["world"])))


class FetcherCacheTests(unittest.TestCase):
    def test_ttl_then_etag_revalidation(self):
        import tempfile
        import threading
        from http.server import BaseHTTPRequestHandler, HTTPServer

        hits = []

        class H(BaseHTTPRequestHandler):
            def do_GET(self):
                hits.append(self.headers.get("If-None-Match"))
                if self.headers.get("If-None-Match") == '"v1"':
                    self.send_response(304)
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("ETag", '"v1"')
                self.end_headers()
                self.wfile.write(b"hello")

            def log_message(self, *a):
                pass

        srv = HTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        url = f"http://127.0.0.1:{srv.server_port}/f"
        try:
            with tempfile.TemporaryDirectory() as d:
                f = newscore.Fetcher(d, ttl=0)
                self.assertEqual(f.get(url), b"hello")
                self.assertEqual(f.bytes, 5)
                self.assertEqual(f.get(url), b"hello")  # ttl=0: revalidated, server answers 304
                self.assertEqual((hits, f.bytes), ([None, '"v1"'], 5))  # no extra bytes downloaded
                fresh = newscore.Fetcher(d, ttl=300)
                self.assertEqual(fresh.get(url), b"hello")
                self.assertEqual(len(hits), 2)  # served from cache, no request
        finally:
            srv.shutdown()
            srv.server_close()

    def test_network_error_returns_none(self):
        f = newscore.Fetcher(timeout=1)
        self.assertIsNone(f.get("http://127.0.0.1:1/nope"))
        self.assertEqual(f.failed, 1)


if __name__ == "__main__":
    unittest.main()
