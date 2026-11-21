# News Reel

A multi-source news feed with a Python command-line reader and an Android app.
The Android app has two build flavors, **Fexed** and **Chiara**, with separate
names, package IDs, topics, sources, colors, and launcher icons.

## Editions

| Flavor | App name | Application ID | Accent | Topics |
|---|---|---|---|---|
| Fexed | Fexed's News Reel | `it.fexed.newsfeed` | Light blue | AI, Tech, Space by default; APOD, Gaming, World, Finance, Local available |
| Chiara | Chiara's News Reel | `it.fexed.newsfeed.chiara` | Green | World, Nature, Botany, Animals, Veterinary Medicine, Chemistry & Biochemistry |

Chiara reuses Fexed's World feeds and has separate source lists for its other
topics. Both editions can be installed side by side. The Python terminal reader
always uses the Fexed topics and sources.

Chiara's sources:

- **World:** BBC World, Al Jazeera, Guardian World, NPR World, France 24, DW,
  Japan Times.
- **Nature:** Mongabay Environment, ScienceDaily Top Environment.
- **Botany:** Botany One, ScienceDaily Botany.
- **Animals:** Mongabay Wildlife, ScienceDaily Wild Animals.
- **Veterinary Medicine:** AVMA News, Veterinary Practice News.
- **Chemistry & Biochemistry:** Chemistry World, C&EN Biological Chemistry,
  ScienceDaily Biochemistry.

## Architecture

- `newscore.py` is the shared, standard-library-only feed core. It fetches RSS
  and Atom feeds, parses and filters stories, deduplicates and sorts them, then
  emits JSON. Feed and topic profiles live here.
- `news.py` renders the Fexed JSON feed in a terminal, with clickable links,
  topic filtering, paging, and saved-JSON input.
- `android/` is a Jetpack Compose app. Chaquopy runs the shared `newscore.py`
  on-device; the selected Gradle flavor chooses the feed profile.
- `tests/` contains standard-library unit tests and RSS, Atom, and HTML fixtures.

The Android build copies `newscore.py` into its generated sources with the
`syncNewscore` Gradle task. Keep this file as the sole source of feed logic;
avoid reimplementing parsing in Kotlin.

## Terminal

Run these commands from the project root:

```powershell
python news.py
python news.py -t apod
python news.py -t gaming -r
python news.py -a
python newscore.py -t space > feed.json
python news.py --json-in feed.json
```

`news.py --help` lists all options. The default age filter is seven days;
`-s` accepts durations such as `90m`, `6h`, or `2d`. Use `-g TEXT` to filter by
headline text or source name, `-u` to show raw URLs, `-r` to refresh feeds, and
`--no-cache` to bypass the terminal cache.

The terminal cache has a five-minute TTL. Refreshing skips the TTL and
revalidates cached responses with ETag/Last-Modified when available.

## Android

Requirements: Java 17-compatible tooling, Android SDK platform 37, and network
access to Gradle dependencies and news feeds. Android embeds Python 3.13 through
Chaquopy and targets `arm64-v8a` and `x86_64`.

From `android/`, running Gradle without a task builds the default **FexedDebug**
variant. Build Chiara explicitly:

```powershell
.\gradlew.bat
.\gradlew.bat assembleChiaraDebug
```

On macOS or Linux, use `./gradlew` for FexedDebug and
`./gradlew assembleChiaraDebug`.

The APKs are written to:

- Fexed: `app/build/outputs/apk/fexed/debug/app-fexed-debug.apk`
- Chiara: `app/build/outputs/apk/chiara/debug/app-chiara-debug.apk`

Install either APK with `adb install -r <path-to-apk>`. `newscore.collect_json`
accepts the flavor's profile, so topic chips and feeds are supplied by the
matching Python profile. The app remembers opened stories locally, dims them in
the list, and supports search, pull-to-refresh, topic selection, and age filters
of `2h`, `8h`, `1d`, and `7d`. Search matches headline text and source names;
swiping left or right across the list switches to the next or previous topic.
Both Android flavors default to `2h`; the terminal reader defaults to `7d`.

Each flavor has its own app label and launcher icon. Fexed keeps the
Windows-95-style news icon; Chiara has a crocodile-with-glasses icon. Their
Material accent colors are light blue and green, respectively.

Android Studio or Gradle creates `android/local.properties` for the local SDK.
That file is machine-specific and intentionally excluded from version control.
Generated Gradle caches, build outputs, and IDE files are excluded as well.

## Tests

Run the Python unit tests from the project root:

```powershell
python -m unittest discover -s tests
```

The tests cover feed parsing, filtering, deduplication, cache behavior, the
JSON schema, and isolation between the Fexed and Chiara profiles.

## JSON schema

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
`color` and `source_color` are xterm-256 color hints.
