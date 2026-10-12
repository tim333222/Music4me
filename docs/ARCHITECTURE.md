# Architecture

## Principle

All decision-making lives in `:core`, a plain Kotlin/JVM module with no Android dependencies. It is
deterministic, fully unit-tested and fast to iterate on. The Android modules are thin adapters:
they fetch, store, play and display, and call into `:core` for every judgment.

```
             ┌──────────────────────────── :app (Compose UI, ViewModels) ───────────────────────────┐
             │ Home · Search · Artists · Albums · Songs · Playlists · Now Playing · Lyrics · DJ ·   │
             │ Library Repair · Settings   — adaptive: compact phone / Titan 2 Elite / tablet       │
             └───────┬──────────────────────────┬──────────────────────────┬───────────────────────┘
                     │                          │                          │
         ┌───────────▼──────────┐   ┌───────────▼──────────┐   ┌───────────▼──────────────┐
         │ :playback            │   │ :data                │   │ :subsonic                │
         │ Media3 ExoPlayer     │   │ Room, DataStore,     │   │ OkHttp client, JSON,     │
         │ MediaLibraryService  │◄──┤ WorkManager sync,    │◄──┤ paging, streaming URLs,  │
         │ Android Auto tree    │   │ downloads, history   │   │ lyrics endpoints         │
         └───────────┬──────────┘   └───────────┬──────────┘   └───────────┬──────────────┘
                     └──────────────────────────┼──────────────────────────┘
                                     ┌──────────▼──────────┐
                                     │ :core  (DONE)       │
                                     └─────────────────────┘
```

## `:core` — implemented

| Package | Responsibility | Key types |
|---|---|---|
| `text` | Normalization, match keys, edit distance, brackets | `TextNormalizer`, `Brackets` |
| `artist` | Credit parsing, identity resolution, overrides | `CreditParser`, `ArtistResolver`, `Resolution`, `ArtistOverride`, `OverrideCodec` |
| `catalog` | Title and version parsing, duplicate suggestions | `TitleParser`, `TitleInfo`, `DuplicateDetector` |
| `lyrics` | LRC and OpenSubsonic lyrics, source choice, line timing | `LrcParser`, `StructuredLyricsMapper`, `LyricsSelector`, `LyricsTimeline` |
| `subsonic` | Address policy, auth, redaction, capabilities, error texts | `EndpointPolicy`, `SubsonicRequestBuilder`, `Redactor`, `ServerCapabilities`, `SubsonicErrors` |
| `recommend` | Catalogue snapshot, taste, scoring, playlists, mixes, intents, optional AI | `Catalog`, `TasteProfile`, `PlaylistEngine`, `PlaylistSpec`, `SmartMixes`, `LocalIntentParser`, `AssistedIntentInterpreter` |
| `search` | Ranking with aliases, featured artists, typos | `SearchIndex` |

## Remaining stages (not started)

Each stage below must be built and tested with the Android SDK; none of it exists yet.

1. **Bootstrap Android modules.** Verify current stable AGP, Compose BOM, Media3 (the spec mentions
   1.11.1), Room, WorkManager and DataStore versions on developer.android.com, add them to
   `libs.versions.toml`, and create the `:data`, `:subsonic`, `:playback` and `:app` modules.
   Suggested package `app.mymusic`, min SDK 26.
2. **`:subsonic`.** OkHttp + kotlinx.serialization. `ping`, `getOpenSubsonicExtensions` →
   `ServerCapabilities`. Full sync via `getArtists`/`getAlbumList2` (paged) + `getAlbum`, or paged
   `search3` with an empty query where supported. Incremental sync via `getIndexes ifModifiedSince` /
   album `changed` dates. Every URL built by `SubsonicRequestBuilder`; every log line through `Redactor`.
   Credentials in Android Keystore-backed encrypted storage. Cleartext allowed only per host via a
   network security config entry created after the user confirms `NeedsHttpConfirmation`.
3. **`:data`.** Room schema from [DATA_MODEL.md](DATA_MODEL.md). A `SyncWorker` (WorkManager,
   foreground for long runs, constrained to network) upserts raw tables, runs `ArtistResolver`
   off the main thread and replaces derived tables in one transaction. Progress via `WorkInfo`.
4. **`:playback`.** `MediaLibraryService` + `MediaLibrarySession` around ExoPlayer: audio focus,
   becoming-noisy, gapless, Bluetooth/headset buttons, notification and lock screen. Queue persisted
   to Room. A library sync never touches the live queue. Playback events → `listening_event`
   rows that feed `TasteProfile`. Downloads via Media3's download manager and cache.
5. **Android Auto.** Browse tree from the same service: Recent, Favourites, Playlists, Smart Mixes,
   Artists, Albums, Genres, Downloads; paged children; browsable vs playable flags; `onSearch` routed
   to `SearchIndex` / `LocalIntentParser`. Test with the Desktop Head Unit.
6. **`:app`.** Compose + Material 3 with window size classes. Compact (Titan 2 Elite): dense lists,
   persistent mini-player, hardware-key shortcuts via `onPreviewKeyEvent` (only keys that are actually
   detected). Expanded (tablet): list-detail panes, persistent player and queue panel.
   Lyrics screen drives highlighting with `LyricsTimeline.activeIndex(position)`, so seek and pause
   can never desynchronize it.
7. **Optional services.** A MusicBrainz client implementing `ExternalArtistKnowledge` (1 request/s,
   cached, user-enabled). An `AiProvider` adapter that decodes the provider's JSON into `AiSpecDraft`.

## Threading and performance

`:core` functions are synchronous and CPU-bound; callers run them on `Dispatchers.Default` and cache
results in Room. Measured on a desktop JVM with 50,000 tracks (see TEST_REPORT.md): full artist
resolution 6.5 s, one-hour mix 0.9 s, track radio 1.1 s, search keystroke 0.1 s. Expect roughly
3–5× longer on a phone. Full resolution therefore runs only inside the background sync, never when
an artist page opens. For libraries well beyond 50,000 tracks, search candidates should first be
narrowed with Room FTS before `SearchIndex` ranks them.
