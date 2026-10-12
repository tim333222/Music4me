# Data model (design for the `:data` module — not yet implemented)

Three layers are kept strictly apart, so a sync can never erase what the user did:

| Layer | Written by | Wiped on re-sync? |
|---|---|---|
| **Raw**: exactly what the server said | sync only | rows upserted; rows for deleted server items marked `missing` |
| **Derived**: the app's interpretation | `ArtistResolver` after each sync | yes, rebuilt in one transaction |
| **User**: corrections, history, playlists, downloads, settings | user / player | **never** |

All server IDs are scoped by `source_id`, so several servers can coexist.

## Raw

```
source(id PK, name, base_url, auth_kind, api_version, server_type, open_subsonic, extensions_json,
       last_full_sync_at, last_incremental_sync_at)
       -- credentials are NOT here: encrypted storage keyed by source id

raw_artist(source_id, server_id, name, mbid, PK(source_id, server_id))
raw_album(source_id, server_id, title, album_artist_credit, year, cover_art_id, changed_at, ...)
raw_track(source_id, server_id, title, artist_credit, album_server_id, album_artist_credit,
          duration_sec, year, track_no, disc_no, bpm, mbid, cover_art_id, suffix, bitrate,
          server_play_count, created_at, starred_at, user_rating,
          structured_json      -- OpenSubsonic artists[], albumArtists[], contributors[]
          , genres_json, missing INTEGER DEFAULT 0, synced_at,
          PK(source_id, server_id))
INDEX raw_track(album_server_id), raw_track(missing)
```

`missing = 1` means the server stopped returning the track. It stays visible as "unavailable"
(and stays playable if downloaded) instead of silently vanishing with its history.

## Derived (output of `Resolution`)

```
artist(id PK, display_name, match_key, mbid)                       -- CanonicalArtist
artist_name(artist_id FK, name, name_key, PK(artist_id, name_key))  -- every spelling/alias, searchable
artist_server_ref(artist_id FK, source_id, server_artist_id)

track_artist(track_key, artist_id FK, role, original_credit, parsed_name,
             source, confidence REAL, status,
             PK(track_key, artist_id, role))
INDEX track_artist(artist_id, role, status)       -- artist pages
INDEX track_artist(track_key)

album_artist(album_key, artist_id FK, original_credit, source, confidence, PK(album_key, artist_id))
track_title(track_key PK, base_title, base_key, edition_signature, version_tags)
artist_suggestion(id PK, kind, artist_ids_json, track_keys_json, description, confidence, dismissed)

-- cached aggregates so artist pages never recompute anything
artist_stats(artist_id PK, track_count, album_count, featured_count, remix_count, top_genres_json)
```

`track_key` = `source_id + ":" + server_id`. Each track exists once; multiple artists are rows in
`track_artist`, never copies of the track.

`artist_suggestion.dismissed` is stored on the user side by suggestion fingerprint, so a dismissed
suggestion does not come back after a rebuild.

## User

```
artist_override(id PK, type, payload TEXT, created_at)  -- payload = OverrideCodec.encode(...)
listening_event(id PK, track_key, started_at, listened_ms, duration_ms, skipped_by_user, context)
INDEX listening_event(track_key, started_at)
favorite(track_key PK, starred_at, pending_server_push)   -- mirrored to server via star/unstar
rating(track_key PK, rating, pending_server_push)

playlist(id PK, name, kind,          -- SERVER | LOCAL | SNAPSHOT | DYNAMIC
         server_id, spec_json,       -- DYNAMIC: a PlaylistSpec, regenerated over time
         explanation_json, created_at, updated_at)
playlist_entry(playlist_id FK, position, track_key, pinned, reason, PK(playlist_id, position))

download(track_key PK, state, bytes_total, bytes_done, file_uri, error, requested_at, completed_at)
lyrics_cache(track_key, source, language, synced, offset_ms, body, fetched_at, PK(track_key, source, language))
lyrics_offset(track_key PK, user_offset_ms)
queue_state(id = 0 PK, items_json, current_index, position_ms, shuffle, repeat, updated_at)
```

Server playlists are pulled into `playlist` with `kind = SERVER`; local edits push back through
`updatePlaylist` where the server supports it.

## FTS for search

```
fts_track   (FTS4, content = raw_track: title)
fts_artist  (FTS4, content = artist_name: name)
fts_album   (FTS4: title)
fts_lyrics  (FTS4, optional, filled in the background only if enabled)
```

FTS narrows the candidates; `core.search.SearchIndex` ranks them and adds featured-artist and typo
matches.

## Sync algorithm

1. Fetch changed raw data (paged), upsert raw tables, mark absent IDs as `missing`.
2. Load raw tracks, raw artists and `artist_override` rows; run `ArtistResolver.resolve` on
   `Dispatchers.Default`.
3. In one transaction: delete and re-insert the derived tables, recompute `artist_stats`.
4. User tables are not touched, and the currently playing queue is not touched.

Migrations: Room auto-migrations for additive changes; explicit `Migration` objects for anything else.
The derived layer can always be rebuilt, so derived-only schema changes may simply drop and rebuild it.
