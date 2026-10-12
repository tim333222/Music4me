# Test report

Generated from the actual test run on 2026-10-11. Nothing here is estimated.

## Environment

- Kotlin 2.4.21 compiler (latest JetBrains release, downloaded from GitHub), JVM target 17
- OpenJDK 21.0.10 on Ubuntu 24.04 (sandbox)
- **No Gradle, no Maven Central, no Android SDK** were reachable. The suite was compiled with `kotlinc`
  and run by `tools/run-core-tests-offline.sh`, using `tools/local-test-shim` as a stand-in for the JUnit
  `@Test` annotation. The test files themselves are standard JUnit 5 + `kotlin.test` and are unchanged for Gradle.
- Compiler warnings in main and test sources: **0**

## Result: 63 passed, 0 failed

### Artist identity (cases A–I and messy real-world credits) — 26 passed

- `accentsAndUnicodeMatchButDisplayIsPreserved`
- `aviciiExampleLibrary`
- `bandNameSuffixesAreNotSplit`
- `caseA_featuringCreditLinksBothArtistsAndKeepsOriginal`
- `caseB_ampersandCollaborationIsSplit`
- `caseB_ampersandKeptWhenWholeNameIsAKnownSingleArtist`
- `caseC_albumArtistAndTrackArtistDiffer`
- `caseD_parentheticalFeaturing`
- `caseE_earthWindAndFireStaysOneArtistEvenWithoutEvidence`
- `caseE_earthWindAndFireStaysOneArtistWithServerEvidence`
- `caseF_remixerIsRecognisedButNotAMainArtist`
- `caseG_caseAndSpacingDuplicatesConsolidateButKeepServerIds`
- `caseH_sameNameDifferentMusicBrainzIdsAreNotMerged`
- `caseH_similarNamesAreOnlySuggestedNeverMerged`
- `caseI_userCorrectionsSurviveResyncAndRestart`
- `caseI_userSplitOfFalselyConsolidatedServerArtists`
- `compilationAlbumsDoNotCreateVariousArtists`
- `corruptOverrideRowsAreSkipped`
- `featuringVariants`
- `lowConfidenceSplitIsSuggestedNotApplied`
- `manualAddAndExcludeTrackArtist`
- `mergeOverrideUsesChosenDisplayName`
- `missingTrackArtistFallsBackToAlbumArtistWithLowerConfidence`
- `remixerFromTitle`
- `structuredOpenSubsonicArtistsAreTrustedFirst`
- `versionNotesAreNotRemixers`

### Editions and duplicates (case J) — 2 passed

- `caseJ_differentEditionsAreNeverCollapsed`
- `titleParsing`

### Lyrics parsing, selection and timing — 5 passed

- `enhancedWordTagsAreStrippedButKept`
- `lrcParsesVariantsSortsAndReportsSkips`
- `plainLyricsAreNotPretendedSynced`
- `structuredLyricsAndSourcePriority`
- `timelineFollowsSeekPauseAndOffsets`

### Subsonic address policy, auth, redaction, capabilities — 3 passed

- `capabilitiesAndErrors`
- `httpsByDefaultAndHttpOnlyOnLanWithConsent`
- `tokenAuthNeverSendsPasswordAndLogsAreRedacted`

### Recommendations and playlists — 17 passed

- `albumJourneyKeepsOrderThenContinues`
- `artistFilterIncludesFeaturedAppearances`
- `artistRadioStartsWithTheArtistAndWidens`
- `collaborationExplorerAndRemixFinder`
- `durationLimitRespected`
- `emptyOrInsufficientMatchesAreHandled`
- `exclusionsStayExcluded`
- `explanationsReflectOnlyCriteriaUsed`
- `favouritesAndSkipsChangeTheRanking`
- `flowOrderingUsesTempoOnlyWhenAvailable`
- `genreRatiosAreApproximatelyHonoured`
- `missingGenreTagDoesNotHideATrack`
- `onlyTracksFromTheCatalogue`
- `recentlyPlayedExclusionWorks`
- `rediscoverAndForgottenGemsUseRealSignals`
- `relatedArtistsExplainWhy`
- `specAdjustmentsArePure`

### Natural-language requests — 3 passed

- `everyExampleProducesAPlayableResultFromTheLibrary`
- `theExampleCommandsMapToReusableConstraints`
- `typosNegationClarificationAndFallback`

### Optional AI: consent, validation, fallback — 3 passed

- `aiDraftIsValidatedAgainstTheLibrary`
- `providerFailureFallsBackGracefully`
- `withoutConsentNothingIsSentAndLocalResultIsUsed`

### Search — 3 passed

- `featuredOnlyArtistFindsTheirTracks`
- `groupsPrefixesPlaylistsAndAccents`
- `typoGetsSuggestionNotEmptyScreen`

### Scale (50,000 tracks) — 1 passed

- `fiftyThousandTracks`

## Scale measurements (desktop JVM)

Synthetic library: 50,000 tracks, 4,000 artists, 30 % multi-artist credits, 11 % without year, 17 % without genre, 20,000 listening events.

| Operation | Time | Test budget |
|---|---|---|
| resolve 50k tracks | 6,491 ms | 30,000 ms |
| build catalogue | 1,137 ms | 10,000 ms |
| taste profile (20k events) | 95 ms | 10,000 ms |
| generate 1-hour mix | 928 ms | 10,000 ms |
| track radio | 1,146 ms | 15,000 ms |
| build search index | 667 ms | 10,000 ms |
| search keystroke | 108 ms | 2,000 ms |

A phone is likely 3–5× slower. Full resolution runs only in the background sync job.

## Bugs found by the tests and fixed

1. **Duration fitting** — a 45-minute mix came out at 43:22 because greedy picking left a gap no remaining
   track fitted. Fixed with a swap-based fitting pass; durations now land within ±max(90 s, 3 %).
2. **Diversity penalty sign error** — penalties were multiplicative, which *raised* the score of
   often-skipped (negative-score) tracks. Now subtractive.
3. **Performance** — fuzzy duplicate detection was O(n²) inside prefix blocks and the playlist loop
   re-sorted all candidates on every pick. Replaced with deletion-neighbourhood candidates and a
   bounded candidate window: track radio 5.5 s → 1.1 s, full resolution 13.2 s → 6.5 s.

One test expectation was wrong rather than the code: "…like Nova Pulse" correctly becomes an artist
radio *seeded* by Nova Pulse; the test had expected a hard filter to only Nova Pulse.

## Not verified

- The Gradle build itself (`./gradlew :core:test`) has not been executed.
- No Android code exists yet: no playback, Android Auto, Room, sync, downloads, UI or APK.
- No real Subsonic/Navidrome server was contacted. Protocol logic is tested in isolation; the token
  hash matches the example in the official Subsonic API documentation.
- The intent parser understands English requests only.
- Mood/energy features are only as good as the BPM tags in the library; no audio analysis exists.

## Definition-of-done checklist (from the original specification)

| Requirement | State |
|---|---|
| Configure a Subsonic-compatible server | Protocol rules done and tested; setup screen not built |
| Index a real catalogue | Not built (resolver ready to consume it) |
| Stream and play from the NAS | Not built |
| Navigate artists, albums, songs | Data logic done; screens not built |
| Collaboration credit visible under each artist | **Done, tested** |
| Avoid obvious wrong splits | **Done, tested** |
| Corrections persist across syncs | **Done, tested** at core level; Room storage not built |
| Search across canonical names and aliases | **Done, tested** (ranking); UI not built |
| Useful playlists from own tracks | **Done, tested** |
| Works without cloud AI | **Done, tested** |
| Lyrics display | Parsing/timing **done, tested**; screen not built |
| Background playback, system controls | Not built |
| Android Auto | Not built |
| Compact phone and tablet layouts | Not built |
| Reproducible build, honest results | Core suite reproducible offline; Gradle build untested |
