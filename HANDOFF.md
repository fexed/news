# News project handoff

This note is intended to let another Copilot agent continue the project on a
different machine or under a different user account. It contains project
architecture, current behavior, decisions, and portable commands; it does not
depend on the previous user's home directory or local environment.

## Project at a glance

The project is a small news feed with a shared Python fetch/parse core and two
front ends:

- `newscore.py` fetches RSS/Atom feeds and the Brutalist Report, normalizes,
  filters, deduplicates, sorts, and emits JSON. It uses only Python's standard
  library and is shared unchanged with Android.
- `news.py` renders the core's JSON in a terminal, with clickable OSC 8 links,
  topic filtering, a pager, and an optional saved-JSON input.
- `android/` is a Jetpack Compose Android client. Chaquopy embeds Python and
  runs `newscore.py` on-device; the app decodes the JSON and renders the feed.
- `tests/` contains stdlib unit tests and RSS/Atom/HTML fixtures.

The Android project copies `../newscore.py` during its build using the
`syncNewscore` Gradle task. Keep that file as the sole source of feed logic;
avoid reimplementing parsing in Kotlin.

## Topics and sources

Default topics: **AI**, **Tech**, and **Space**. Opt-in topics: **APOD**,
**Gaming**, **World**, **Finance**, and **Local**. Selecting a topic includes
only that topic; `-a` includes all topics. The Android topic chips are based on
the topic list returned in JSON.

Sources are declared in `newscore.py` in `FEEDS` as `(name, topic_id, URL,
xterm_color)` tuples. Current groups:

- AI: TechCrunch AI, MIT Technology Review, Hugging Face, DeepMind, OpenAI,
  Guardian AI, MarkTechPost.
- Tech: Gizmodo, 404 Media, plus Brutalist Report entries gathered by the core
  when Tech is selected.
- Space: SpaceNews, Space.com, NASA, Spaceflight Now, NASASpaceflight,
  Universe Today, Phys.org.
- APOD: NASA APOD only, using `https://science.nasa.gov/feed/apod-basic/`.
  The terminal renderer prefixes its tag with `📷`.
- Gaming: PC Gamer, Eurogamer, Rock Paper Shotgun, Kotaku, VGC,
  GamesIndustry.biz, Nintendo Life, Gematsu, IGN, Game Developer.
- World: BBC World, Al Jazeera, Guardian World, NPR World, France 24, DW,
  Japan Times.
- Finance: CNBC, MarketWatch, WSJ Markets, Bloomberg, FT, CoinDesk,
  Cointelegraph, Federal Reserve.
- Local: Lucca in Diretta, ANSA Toscana, ANSA, Punto Informatico, Repubblica.

Some RSS feeds do not provide categories; their tag falls back to the topic
label. The APOD feed endpoint is the current NASA Science endpoint; the old
`apod.nasa.gov/apod.rss` URL redirects to an HTML page and must not be used.
Wired was explicitly removed from sources. Techmeme is also excluded.

## Important behavior and decisions

- The default terminal age filter is seven days. The Android UI currently asks
  for `30d` by default (`UiState.since` in `NewsViewModel.kt`); keep that
  distinction in mind if changing defaults.
- Cache responses for five minutes. `-r` / `--refresh` skips the TTL and
  revalidates with ETag/Last-Modified; `--no-cache` bypasses reads and writes.
- Headlines are sorted newest first, deduplicated by normalized URL, and
  limited to at most 25 entries per feed before merging.
- Sponsorship and promotional/deal spam filters are implemented in
  `newscore.py`. Do not add a blanket `PAID`-tag exclusion; that was explicitly
  reverted.
- Terminal stories are clickable, but the terminal cannot reliably observe
  whether a link was opened. Android does observe taps and stores opened story
  IDs in app-local `SharedPreferences`; opened headlines are dimmed. This cache
  is local to the Android installation.
- In the Android UI, topic chips and feed stats stay fixed while the title,
  search field, and headlines scroll together. A feed request (topic change,
  submitted search, or refresh) scrolls the list to the top. Pull-to-refresh
  forces a network revalidation.
- Android launcher icon assets are in `android/app/src/main/res/mipmap-*`.
- `brutalist.py` lives outside this project in the original scripts collection.
  It must not be modified, and this project should not import or depend on it.
  The shared core fetches Brutalist Report itself.

## JSON contract

`newscore.py` emits schema version 1:

```text
{
  version,
  generated_at,
  stats: {fetch_seconds, bytes, sources_ok, sources_failed},
  topics: [{id, label, color, default, selected}],
  items: [{
    id, title, url, source, source_color, topic, tag, published, origin
  }]
}
```

`published` is UTC ISO format. `id` is a stable hash of the normalized URL.
`color` and `source_color` are xterm-256 color hints. Kotlin models live in
`android/app/src/main/java/it/fexed/newsfeed/NewsRepository.kt`; tolerate
unknown JSON fields when decoding.

## Portable setup and commands

Run Python commands from this directory:

```sh
python3 -m unittest discover -s tests
python3 news.py
python3 news.py -t apod
python3 news.py -t gaming -r
python3 news.py -a
python3 newscore.py -t space > feed.json
python3 news.py --json-in feed.json
```

Build Android from `android/`:

```sh
./gradlew assembleDebug
```

The debug APK is written to
`android/app/build/outputs/apk/debug/app-debug.apk`. Installing it requires an
Android SDK/device:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requirements include Python 3 for the terminal/tests, Java 17-compatible
tooling for Gradle, Android SDK platform 37, and network access to Gradle
dependencies and news feeds. Chaquopy bundles Python 3.13 for Android and
targets `arm64-v8a` and `x86_64`.

Do not transfer or commit generated `android/local.properties`, `.gradle/`,
`build/`, or IDE workspace files as portable project configuration. On a new
machine, install/configure the Android SDK and let Android Studio or Gradle
create the local SDK path. Transfer the project sources, tests, wrapper, and
launcher resources.

## Verification state at handoff

The last APOD change was verified by running the Python tests (12 passed),
fetching live APOD entries with `python3 news.py -t apod -r`, and building the
Android debug APK successfully. Subsequent UI changes (opened-story tracking,
scroll-to-top, and moving search/title into the scroll container) were each
built successfully. Re-run the relevant checks after any further changes.

## Suggested continuation

Start by checking the received directory and Android SDK configuration, then
run the Python test suite and `cd android && ./gradlew assembleDebug`. Do not
assume generated build output or a previously connected device transfers with
the project. Preserve existing source choices and defaults unless the user
asks to change them.
