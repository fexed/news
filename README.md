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
- **Nature:** Mongabay Environment, ScienceDaily Top Environment, Frontiers in
  Ecology and Evolution (peer-reviewed papers).
- **Botany:** Botany One, ScienceDaily Botany, Frontiers in Plant Science
  (peer-reviewed papers).
- **Animals:** Mongabay Wildlife, ScienceDaily Wild Animals, Frontiers in Animal
  Science (peer-reviewed papers).
- **Veterinary Medicine:** AVMA News, Veterinary Practice News, Frontiers in
  Veterinary Science (peer-reviewed papers).
- **Chemistry & Biochemistry:** Chemistry World, C&EN Biological Chemistry,
  ScienceDaily Biochemistry, Frontiers in Chemistry, Frontiers in Molecular
  Biosciences (peer-reviewed papers).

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
variant. Fexed and Debug are also marked as Android Studio's defaults; an
already selected variant may need to be changed via **Build > Select Build
Variant** after syncing. Build Chiara explicitly:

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
matching Python profile. The app remembers opened stories locally and dims them
in the list. Long-press headlines to select one or more and add them to the
persistent local **To read** list; its separate view keeps saved stories across
feed refreshes and topic/timeframe changes, and supports selecting and removing
stories. The pinned **To read** bookmark beside the topic chips shows the saved
count; select a topic to return to that feed. The badge shows 99+ above 99 saved
items. Fexed and Chiara keep separate lists. The app also
supports search, pull-to-refresh, topic selection, and age filters of `2h`,
`8h`, `1d`, and `7d`. Search matches headline text and source names; swiping
left or right across the feed switches to the next or previous topic. Both
Android flavors default to `2h`; the terminal reader defaults to `7d`.

The selected topic view is filled in the scrolling topic strip. When **Default**
is selected, outlined topic chips indicate which topics it includes; tap any
topic to open just that topic. Faded strip edges indicate more choices.

### Offline reading

Both editions automatically download text for new and existing To read items
in the background when a network is available. To read shows download status
and lets you retry failures; saved stories remain in the list if extraction
fails. Tapping a story with an offline copy opens a text reader with an
**Open original** option. Removing a saved story deletes its offline copy.
Copies are stored privately on the device, separately for each edition.

The reader preserves paragraphs but not images or page formatting. Some
publishers block access or provide incomplete, dynamic, or paywalled text.
Offline summaries use the saved text when an on-device model is available.

Use the search button in the header to reveal headline search; submit using the
keyboard Search action. Closing the field preserves the active filter, indicated
by the highlighted search icon; use the clear button to remove it. Select the
current age filter in the header to change the timeframe.

Use the **Watches** eye icon in the header to add or remove keywords. Stories whose
titles contain a watched keyword are outlined in the feed and To read list;
matching is case-insensitive. Watches are stored locally and separately for
each flavor.

Each flavor has its own app label and launcher icon. Fexed keeps the
Windows-95-style news icon; Chiara has a crocodile-with-glasses icon. Their
Material accent colors are light blue and green, respectively.

### On-device article summaries

Each feed row has a separate **Summarize** action; tapping the headline still
opens the article. Summarization fetches the linked page on demand, extracts
readable article text, and rejects pages that are too short or not public HTTPS
HTML. Article text is processed on-device and is not sent to a remote
summarization service.

The app offers providers reported as usable by the current device:

- **Gemini Nano** through ML Kit GenAI and Android's model service. Android
  manages its model download. This provider supports English, Japanese, and
  Korean; it is omitted when the device reports it unavailable. A missing
  Gemini Nano feature does not hide another compatible provider.
- **Gemma 3 1B with LiteRT-LM** for Tensor G3 and Tensor G5 devices, using a
  separate model configuration for each generation. Tensor G3 uses an optional
  584 MB community int4 model on GPU, with CPU fallback; this replaces the
  incompatible G3 NPU bundle. Tensor G5 uses an optional 1.65 GB community
  int8 NPU model. Both downloads are pinned, stored in the app-private no-backup
  directory, and verified by SHA-256. The app labels these models experimental,
  does not silently switch providers, and lets the user remove a downloaded
  model. Runtime compatibility and the 15-second goal have not been validated
  in this app on Tensor G3. Gemma terms apply before download.

When both providers are available, the first summary asks which to use and
remembers the choice. The provider can be changed from the summary sheet.
Article fetching, model download, model initialization, and summary inference
durations are shown separately so warm inference can be checked against the
15-second goal on Pixel 10 Pro.

### Reading-time estimates

Feed rows show a muted estimate such as **15m read** beside the topic tag once
it is available. When a row becomes visible, the app fetches and extracts its
public HTTPS article page in the background. It estimates one minute per 200
words, rounded up, with a one-minute minimum; this is a rough reading-time
estimate, not a publisher-provided value. Pages that are blocked or cannot be
extracted do not show an estimate. Only visible rows trigger these requests;
separately, To read articles can be stored for offline reading.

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
