# MyMusic

An intelligent Android player for a personal music library served by a Subsonic-compatible server
(Navidrome, OpenSubsonic, Airsonic, Subsonic). Its core idea: **metadata is evidence, not truth.**
The player builds its own understanding of who made what, while never touching your files or tags.

## Status — read this first

| Part | State |
|---|---|
| `:core` — artist identity, editions, lyrics parsing, Subsonic protocol rules, recommendations, playlists, natural-language requests, search ranking | **Implemented. 63/63 tests pass.** Built with Kotlin 2.4.21 on JDK 21. |
| Gradle build for `:core` | Written, **not yet executed** (the build sandbox had no access to Maven Central / Gradle). |
| Android modules: Room database, Subsonic HTTP client + sync, Media3 playback service, Android Auto, downloads, Compose UI (phone / Titan 2 Elite / tablet) | **Not started.** No APK exists yet. |

Nothing in this repository is presented as working unless it was compiled and tested.
See [docs/TEST_REPORT.md](docs/TEST_REPORT.md) for exactly what was verified and how.

## Repository layout

```
MyMusic/
├── settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml
├── core/                       pure Kotlin/JVM, no Android dependencies
│   ├── src/main/kotlin/app/mymusic/core/
│   │   ├── text/               normalization, match keys, edit distance, bracket parsing
│   │   ├── artist/             credit parser, identity resolver, user overrides
│   │   ├── catalog/            title/version parsing, duplicate-file suggestions
│   │   ├── lyrics/             LRC parser, OpenSubsonic structured lyrics, source selection, timeline
│   │   ├── subsonic/           endpoint policy, token/API-key auth, redaction, capabilities, errors
│   │   ├── recommend/          catalogue, taste profile, playlist engine, smart mixes,
│   │   │                       intent parser, optional-AI validation
│   │   └── search/             unified search ranking with aliases, featured artists, typos
│   └── src/test/kotlin/        63 tests incl. a 50,000-track scale test
├── tools/
│   ├── run-core-tests-offline.sh   runs the suite without Gradle (kotlinc + JDK only)
│   └── local-test-shim/            stand-in for the JUnit @Test annotation, offline use only
└── docs/
    ├── ARCHITECTURE.md         module plan and the remaining Android stages
    ├── ARTIST_RESOLUTION.md    how artist aggregation works, rules and thresholds
    ├── DATA_MODEL.md           Room schema design for the Android data layer
    └── TEST_REPORT.md          what was verified, timings, known limitations
```

## Building and testing

**With Gradle (normal case).** Requires JDK 17+ and internet access for dependencies. The Gradle
wrapper is not included (it could not be downloaded in the build sandbox); create it once:

```bash
gradle wrapper --gradle-version <current stable>   # or open the folder in Android Studio
./gradlew :core:test
```

**Without Gradle** (how the suite was actually run so far):

```bash
KOTLIN_HOME=/path/to/kotlinc ./tools/run-core-tests-offline.sh
```

## How the intelligence works, in short

**Artists.** Every credit is parsed into roles (primary, featured, remixer, album artist, composer)
with a confidence score and an evidence source. Featuring markers are strong evidence; list separators
(`&`, `,`, `x`, `/`, `and`) are weak evidence. A split is applied only when the evidence is strong,
for instance when both names also exist on their own in your library. So `Avicii & Nicky Romero` is
split, while `Earth, Wind & Fire` and `Mumford & Sons` stay whole. Doubtful cases keep the original
credit and appear as suggestions. Your corrections always win and survive every sync.
Details: [docs/ARTIST_RESOLUTION.md](docs/ARTIST_RESOLUTION.md).

**Playlists.** Every request — a smart-mix preset, a typed sentence or an optional AI draft — becomes
one structured `PlaylistSpec`. The engine filters the catalogue, scores tracks from your favourites,
completions, skips and their recency, picks with diversity rules and duration fitting, orders the
result, and explains the criteria it actually used. It works entirely offline and never returns a
track that is not in your library. Mood and energy are only used when BPM or measured energy exists,
and the engine says so when it does not.

**Optional AI.** Off by default. With consent, only the request text, genre names and the artist
names you mentioned are sent — never audio, lyrics, history or the library. The AI's draft is checked
against your catalogue; anything that does not exist is dropped and reported.

## Connecting to your server (for the upcoming Android app)

The protocol rules are already implemented and tested in `core/subsonic`:

- Enter the address with or without `https://`; HTTPS is assumed. A trailing `/rest` is removed.
- Plain `http://` is accepted **only** for local-network hosts (private IPs, `*.local`, `*.lan`,
  single-label names such as `nas`) and only after you confirm it.
- Login uses Subsonic token authentication (your password is never sent) or an OpenSubsonic API key
  when the server advertises `apiKeyAuthentication`.
- Navidrome: enable OpenSubsonic (default in current versions) so multi-artist data and synced lyrics
  (`songLyrics` extension) are available. Older servers fall back to plain credits and `getLyrics`.

## Privacy

No analytics. No credentials in code or logs (`Redactor` strips tokens, salts, passwords and API keys).
Original audio files and tags are never modified; all corrections are local records.
