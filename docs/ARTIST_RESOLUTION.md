# Artist resolution

Code: `core/src/main/kotlin/app/mymusic/core/artist/` (`CreditParser`, `ArtistResolver`, `Model`,
`OverrideCodec`). Tests: `ArtistResolverTest` (26 tests, cases A–J and more).

## Goal

A track exists **once** (keyed by its server ID) and is linked to **many** artists, each link carrying
a role, the original credit text, the parsed name, an evidence source, a confidence and a status.
Original metadata is never changed; the resolver is a pure function that is re-run after each sync:

```
resolve(serverTracks, serverArtists, userOverrides) -> Resolution
```

The same inputs always produce the same output (artist IDs are derived from normalized names, not
from processing order), so a full re-sync cannot shuffle identities or lose corrections.

## Evidence hierarchy

Lower number wins when two sources disagree about the same link (`EvidenceSource` ordinal):

| # | Source | Example | Default confidence |
|---|---|---|---|
| 1 | `USER_OVERRIDE` | "Hall & Oates is one artist" | 1.0, status CONFIRMED |
| 2 | `SERVER_STRUCTURED` | OpenSubsonic `artists[]`, `albumArtists[]`, `contributors[]` | 1.0 |
| 3 | `KNOWN_IDENTITY` | name exists as its own server artist or standalone credit | 0.95 |
| 4 | `TRACK_AND_ALBUM_FIELDS` | no track artist, fall back to album artist | 0.75 |
| 5 | `CREDIT_PARSE` | splitting `A feat. B`, `A & B` | 0.4 – 0.95 |
| 6 | `TITLE_PARSE` | `Song (feat. B)`, `Song (X Remix)` | ≤ 0.9 / ≤ 0.85 |
| 7 | `EXTERNAL_METADATA` | cached MusicBrainz aliases (interface only so far) | — |
| 8 | `FUZZY_MATCH` | similar spellings | never applied, suggestion only |

Structured server artists are trusted when they are *informative*: more than one entry, or one entry
whose name differs from the display credit. A single entry identical to the display string (common
with untagged files on Navidrome) is treated as a name to parse, not as proof that it is one artist.

## Thresholds (`ParserConfig`, `ResolverConfig`)

- `autoAcceptThreshold = 0.75`: at or above, a split is applied (status AUTO_ACCEPTED).
- `suggestThreshold = 0.5`: between the two, the whole credit stays the artist and the parts are
  stored as SUGGESTED links plus a `POSSIBLE_SPLIT` entry for the Library Repair screen.
- Below 0.5: the whole credit is kept and nothing is suggested.

All values are configurable. Suggested links are hidden from artist pages unless the UI asks for them.

## How a credit is split

1. **User rules first.** `ForceSplit` and `NoSplit` overrides are applied verbatim.
2. **Attested names stay whole**, unless they are combinations of other attested names. A name is
   attested if it is a server artist, appears alone as a credit somewhere, or is named in an override.
   That single rule handles both directions:
   - `Earth, Wind & Fire` is a server artist and no part exists alone, so it is not split.
   - `Avicii & Nicky Romero` may be a server artist too, but `Avicii` and `Nicky Romero` both exist
     alone, so it is split (and the combined entry disappears from browsing).
3. **Brackets.** `(feat. X)` / `[ft. X]` / `(with X)` become featured artists (0.95). `(X Remix)`,
   `(X Edit)`, `(X Rework)`… become remixers (0.85) unless X is a generic word: `Radio Edit`,
   `Extended Mix` and `Original Mix` are version notes, not people. A bare `(Remix)` marks the last
   list item of the credit as the remixer (`Original Artist, Remixer (Remix)`, case F).
4. **Featuring markers** `feat.`, `ft.`, `featuring` (any case) split main from featured artists (0.95).
5. **List separators**, each with a base confidence used only when no names are attested:

   | Separator | Base | Note |
   |---|---|---|
   | `;` | 0.90 | typical multi-value tag separator |
   | `vs.` / `versus` | 0.85 | |
   | ` & `, ` with `, ` / ` | 0.75 | auto-accepted by default |
   | `, ` | 0.70 | suggestion only |
   | ` x ` | 0.70 | suggestion only; `Malcolm X` is safe (needs spaces on both sides) |
   | ` + ` | 0.60 | |
   | ` and ` | 0.50 | many band names contain "and" |
   | `/` without spaces | 0.45 | protects `AC/DC` |

   Adjustments: all parts attested → 0.95; some parts attested → 0.8; three or more single-word parts
   → −0.3 (band-name pattern). The lowest separator confidence in the credit is used.
6. **Band suffixes are re-joined**: a part starting with *the, his, her, their, sons, friends,
   orchestra, band, brothers, sisters, co, company, crew, gang, family, machine* is glued back to the
   previous part (`Mumford & Sons`, `Bob Marley & The Wailers`, `Florence + the Machine`), unless that
   part is itself an attested artist (`… & The Weeknd`).

## Identity: when are two names the same artist?

- **Match key**: Unicode NFKD, accents and case removed, `&`/`+` → `and`, punctuation and spaces
  removed, a few letters folded (ø→o, ß→ss…). `Beyoncé` = `Beyonce`; `AVICII` = `Avicii `.
  Display spellings are kept; the most frequent spelling (server entries weigh more) is shown.
- Same key ⇒ same identity, **except** when MusicBrainz IDs prove they differ (case H: two artists
  named Nirvana stay apart; text-only credits for that name become SUGGESTED plus an `AMBIGUOUS_NAME`
  entry), or when the user said `KeepSeparate`.
- Merges come only from overrides (`Merge`, `Alias`) or external alias data, never from fuzzy matching.
- **Fuzzy suggestions** (never applied): names equal apart from a leading "The", or within edit
  distance 1 (keys of 5–8 characters) / 2 (9+). Found via deletion-neighbourhood candidates, which is
  near-linear even for very large libraries.

## Albums

Album artists are linked to the album, separately from track artists (case C). Album artists such as
*Various Artists* mark compilations and create no artist. A track with no artist at all falls back to
the album artist with lower confidence.

## User overrides

| Override | Meaning |
|---|---|
| `Merge(names, displayName)` | these names are one artist |
| `Alias(alias, canonical)` | another name for an artist |
| `KeepSeparate(serverArtistIds)` | undo an automatic consolidation |
| `NoSplit(credit)` | this credit is one artist |
| `ForceSplit(credit, parts)` | this credit is exactly these artists |
| `AddTrackArtist(trackId, name, role)` | add a link (status CONFIRMED) |
| `ExcludeTrackArtist(trackId, name)` | remove a link from that artist's page |

Overrides are keyed by stable values (normalized names, server IDs) and stored as rows.
`OverrideCodec` defines the payload format; unreadable rows are skipped rather than crashing a sync.

## Editions and duplicates

Tracks are never merged. `TitleParser` extracts a base title plus version tags (live, remaster,
remix, acoustic, demo, radio edit…) and the raw notes, so a 2011 and a 2019 remaster are different
editions. `DuplicateDetector` only *suggests* duplicates: same base title, same primary artists, same
edition and durations within 2 s.

## Known limitations

- Without any server evidence, a two-part credit such as `Simon & Garfunkel` is split by the `&` rule.
  In practice the server's artist index attests the duo and prevents it; otherwise one `NoSplit` fixes
  it permanently.
- Separator and featuring vocabulary is Latin-script centred (`feat.`, `&`, `,`…). Names in other
  scripts are matched correctly, but script-specific separators such as `、` are not yet recognized.
- MusicBrainz enrichment exists as the `ExternalArtistKnowledge` interface; no client is implemented.
