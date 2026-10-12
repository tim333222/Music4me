package app.mymusic.core.artist

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun t(id: String, title: String, artist: String?, album: String? = null, albumArtist: String? = null, structured: List<ServerArtistRef> = emptyList()) =
    RawTrack(serverId = id, title = title, artistCredit = artist, albumId = album, albumTitle = album, albumArtistCredit = albumArtist, structuredArtists = structured)

class ArtistResolverTest {
    private val resolver = ArtistResolver()

    private fun Resolution.idOf(name: String) = assertNotNull(artistByName(name), "artist '$name' should exist").id
    private fun Resolution.names() = artists.values.map { it.displayName }.toSet()

    @Test
    fun caseA_featuringCreditLinksBothArtistsAndKeepsOriginal() {
        val r = resolver.resolve(listOf(t("1", "Wake Me Up", "Artist A feat. Artist B")), emptyList())
        assertEquals(setOf("1"), r.tracksFor(r.idOf("Artist A")))
        assertEquals(setOf("1"), r.tracksFor(r.idOf("Artist B")))
        val links = r.linksForTrack("1")
        assertEquals(CreditRole.PRIMARY, links.first { it.artistId == r.idOf("Artist A") }.role)
        assertEquals(CreditRole.FEATURED, links.first { it.artistId == r.idOf("Artist B") }.role)
        assertTrue(links.all { it.originalCredit == "Artist A feat. Artist B" }, "original credit preserved on every link")
        assertFalse("Artist A feat. Artist B" in r.names(), "the combined string is not an artist")
    }

    @Test
    fun featuringVariants() {
        for ((i, credit) in listOf("A1 ft. B1", "A1 Ft B1", "A1 featuring B1", "A1 FEAT. B1", "A1 (feat. B1)", "A1 [ft. B1]").withIndex()) {
            val r = resolver.resolve(listOf(t("$i", "Song", credit)), emptyList())
            assertEquals(setOf("A1", "B1"), r.names(), "credit: $credit")
        }
    }

    @Test
    fun caseB_ampersandCollaborationIsSplit() {
        val r = resolver.resolve(listOf(t("1", "I Could Be the One", "Artist A & Artist B")), emptyList())
        assertEquals(setOf("1"), r.tracksFor(r.idOf("Artist A")))
        assertEquals(setOf("1"), r.tracksFor(r.idOf("Artist B")))
    }

    @Test
    fun caseB_ampersandKeptWhenWholeNameIsAKnownSingleArtist() {
        val r = resolver.resolve(listOf(t("1", "The Sound of Silence", "Simon & Garfunkel")), listOf(ServerArtistRef("s1", "Simon & Garfunkel")))
        assertEquals(setOf("Simon & Garfunkel"), r.names())
    }

    @Test
    fun caseC_albumArtistAndTrackArtistDiffer() {
        val r = resolver.resolve(listOf(t("1", "Guest Song", "Artist B", album = "alb1", albumArtist = "Artist A")), emptyList())
        val a = r.idOf("Artist A"); val b = r.idOf("Artist B")
        assertEquals(setOf("alb1"), r.albumsFor(a), "album stays under its album artist")
        assertTrue(r.albumsFor(b).isEmpty())
        assertEquals(setOf("1"), r.tracksFor(b), "track discoverable under its track artist")
        assertTrue(r.tracksFor(a).isEmpty(), "album artist is not invented as the track artist")
    }

    @Test
    fun caseD_parentheticalFeaturing() {
        val r = resolver.resolve(listOf(t("1", "Song", "Artist A (feat. Artist B)")), emptyList())
        assertEquals(setOf("Artist A", "Artist B"), r.names())
        assertTrue(r.names().none { it.contains("feat", ignoreCase = true) })
    }

    @Test
    fun caseE_earthWindAndFireStaysOneArtistWithServerEvidence() {
        val r = resolver.resolve(listOf(t("1", "September", "Earth, Wind & Fire")), listOf(ServerArtistRef("s1", "Earth, Wind & Fire")))
        assertEquals(setOf("Earth, Wind & Fire"), r.names())
    }

    @Test
    fun caseE_earthWindAndFireStaysOneArtistEvenWithoutEvidence() {
        val r = resolver.resolve(listOf(t("1", "September", "Earth, Wind & Fire")), emptyList())
        assertEquals(setOf("Earth, Wind & Fire"), r.names(), "3 single-word parts is not enough evidence to split")
    }

    @Test
    fun bandNameSuffixesAreNotSplit() {
        val credits = listOf("Mumford & Sons", "Bob Marley & The Wailers", "Florence + the Machine", "Hootie & the Blowfish")
        val r = resolver.resolve(credits.mapIndexed { i, c -> t("$i", "Song $i", c) }, emptyList())
        assertEquals(credits.toSet(), r.names())
    }

    @Test
    fun caseF_remixerIsRecognisedButNotAMainArtist() {
        val r = resolver.resolve(listOf(t("1", "Song", "Original Artist, Remixer Name (Remix)")), emptyList())
        val orig = r.idOf("Original Artist"); val rem = r.idOf("Remixer Name")
        assertEquals(setOf("1"), r.tracksFor(orig, setOf(CreditRole.PRIMARY)))
        assertTrue(r.tracksFor(rem, setOf(CreditRole.PRIMARY)).isEmpty(), "remixer is not a primary artist")
        assertEquals(setOf("1"), r.tracksFor(rem, setOf(CreditRole.REMIXER)))
    }

    @Test
    fun remixerFromTitle() {
        val r = resolver.resolve(listOf(t("1", "Levels (Skrillex Remix)", "Avicii")), emptyList())
        assertEquals(setOf("1"), r.tracksFor(r.idOf("Skrillex"), setOf(CreditRole.REMIXER)))
        assertTrue(r.tracksFor(r.idOf("Skrillex"), setOf(CreditRole.PRIMARY)).isEmpty())
        assertEquals("Levels", r.titles["1"]!!.baseTitle)
    }

    @Test
    fun versionNotesAreNotRemixers() {
        val r = resolver.resolve(listOf(t("1", "Song (Radio Edit)", "A"), t("2", "Song (Extended Mix)", "A"), t("3", "Song (Original Mix)", "A")), emptyList())
        assertEquals(setOf("A"), r.names())
    }

    @Test
    fun caseG_caseAndSpacingDuplicatesConsolidateButKeepServerIds() {
        val server = listOf(ServerArtistRef("s1", "AVICII"), ServerArtistRef("s2", "Avicii "), ServerArtistRef("s3", "Avicii"))
        val r = resolver.resolve(listOf(
            t("1", "Levels", "AVICII", structured = listOf(server[0])),
            t("2", "Hey Brother", "Avicii", structured = listOf(server[2])),
        ), server)
        val a = r.idOf("avicii")
        assertEquals(1, r.artists.size)
        assertEquals(setOf("s1", "s2", "s3"), r.artists[a]!!.serverArtistIds)
        assertEquals(setOf("1", "2"), r.tracksFor(a))
        assertEquals("Avicii", r.artists[a]!!.displayName, "most common spelling wins for display")
    }

    @Test
    fun caseH_sameNameDifferentMusicBrainzIdsAreNotMerged() {
        val n1 = ServerArtistRef("s1", "Nirvana", musicBrainzId = "mb-us")
        val n2 = ServerArtistRef("s2", "Nirvana", musicBrainzId = "mb-uk")
        val r = resolver.resolve(listOf(
            t("1", "Lithium", "Nirvana", structured = listOf(n1)),
            t("2", "Rainbow Chaser", "Nirvana", structured = listOf(n2)),
        ), listOf(n1, n2))
        val owners = listOf("1", "2").map { tid -> r.linksForTrack(tid).single { it.role == CreditRole.PRIMARY }.artistId }
        assertNotEquals(owners[0], owners[1], "two different artists")
        assertTrue(r.suggestions.any { it.kind == SuggestionKind.AMBIGUOUS_NAME })
    }

    @Test
    fun caseH_similarNamesAreOnlySuggestedNeverMerged() {
        val r = resolver.resolve(listOf(t("1", "a", "DJ Shadow"), t("2", "b", "DJ Shadowx"), t("3", "c", "The Weeknd"), t("4", "d", "Weeknd")), emptyList())
        assertEquals(4, r.artists.size)
        assertTrue(r.suggestions.any { it.kind == SuggestionKind.POSSIBLE_DUPLICATE_ARTIST && it.description.contains("Weeknd") })
        assertTrue(r.suggestions.any { it.kind == SuggestionKind.POSSIBLE_DUPLICATE_ARTIST && it.description.contains("DJ Shadow") })
    }

    @Test
    fun caseI_userCorrectionsSurviveResyncAndRestart() {
        val tracks = listOf(
            t("1", "Song", "Hall & Oates"),
            t("2", "Other", "Daryl Hall & John Oates"),
            t("3", "Collab", "Duo Name"),
        )
        val overrides = listOf(
            ArtistOverride.NoSplit("Hall & Oates"),
            ArtistOverride.Alias("Daryl Hall & John Oates", "Hall & Oates"),
            ArtistOverride.ForceSplit("Duo Name", listOf("Person One", "Person Two")),
        )
        // "Restart": overrides are encoded to storage and decoded by a fresh resolver instance.
        val stored = overrides.map(OverrideCodec::encode)
        val restored = stored.mapNotNull(OverrideCodec::decode)
        assertEquals(overrides, restored)

        val first = ArtistResolver().resolve(tracks, emptyList(), restored)
        // "Full re-sync": the server returns the same data again (new list instances, shuffled order).
        val second = ArtistResolver().resolve(tracks.reversed().map { it.copy() }, emptyList(), stored.mapNotNull(OverrideCodec::decode))
        for (r in listOf(first, second)) {
            val ho = r.idOf("Hall & Oates")
            assertEquals(setOf("1", "2"), r.tracksFor(ho), "alias merged")
            assertEquals("Hall & Oates", r.artists[ho]!!.displayName)
            assertEquals(setOf("3"), r.tracksFor(r.idOf("Person One")))
            assertEquals(setOf("3"), r.tracksFor(r.idOf("Person Two")))
            assertNull(r.artistByName("Duo Name"))
        }
        assertEquals(first.trackLinks, second.trackLinks, "deterministic across syncs")
    }

    @Test
    fun caseI_userSplitOfFalselyConsolidatedServerArtists() {
        val a = ServerArtistRef("s1", "Prism"); val b = ServerArtistRef("s2", "PRISM")
        val tracks = listOf(t("1", "x", "Prism", structured = listOf(a)), t("2", "y", "PRISM", structured = listOf(b)))
        assertEquals(1, resolver.resolve(tracks, listOf(a, b)).artists.size)
        val split = resolver.resolve(tracks, listOf(a, b), listOf(ArtistOverride.KeepSeparate(setOf("s1", "s2"))))
        assertEquals(2, split.artists.size)
    }

    @Test
    fun manualAddAndExcludeTrackArtist() {
        val tracks = listOf(t("1", "Song", "Artist A feat. Artist B"))
        val r = resolver.resolve(tracks, emptyList(), listOf(
            ArtistOverride.ExcludeTrackArtist("1", "Artist B"),
            ArtistOverride.AddTrackArtist("1", "Artist C", CreditRole.FEATURED),
        ))
        assertTrue(r.artistByName("Artist B") == null || r.tracksFor(r.idOf("Artist B")).isEmpty())
        val c = r.linksForTrack("1").single { it.artistId == r.idOf("Artist C") }
        assertEquals(AssociationStatus.CONFIRMED, c.status)
        assertEquals(EvidenceSource.USER_OVERRIDE, c.source)
    }

    @Test
    fun mergeOverrideUsesChosenDisplayName() {
        val r = resolver.resolve(listOf(t("1", "a", "Tiësto"), t("2", "b", "DJ Tiesto")), emptyList(),
            listOf(ArtistOverride.Merge(setOf("DJ Tiesto", "Tiësto"), "Tiësto")))
        assertEquals(1, r.artists.size)
        assertEquals("Tiësto", r.artists.values.single().displayName)
        assertEquals(setOf("1", "2"), r.tracksFor(r.artists.keys.single()))
    }

    @Test
    fun accentsAndUnicodeMatchButDisplayIsPreserved() {
        val r = resolver.resolve(listOf(t("1", "a", "Beyoncé"), t("2", "b", "Beyonce"), t("3", "c", "坂本龍一"), t("4", "d", "Sigur Rós")), emptyList())
        assertEquals(setOf("1", "2"), r.tracksFor(r.idOf("BEYONCE")))
        assertNotNull(r.artistByName("坂本龍一"))
        assertEquals("Sigur Rós", r.artistByName("sigur ros")!!.displayName)
    }

    @Test
    fun aviciiExampleLibrary() {
        val tracks = listOf(
            t("1", "Wake Me Up", "Avicii"),
            t("2", "Wake Me Up", "Avicii feat. Aloe Blacc"),
            t("3", "I Could Be the One", "Avicii & Nicky Romero"),
            t("4", "My Feelings for You", "Avicii, Sebastien Drums"),
            t("5", "Collab", "Avicii vs. Other Artist"),
            t("6", "Something", "Nicky Romero"),
        )
        val r = resolver.resolve(tracks, listOf(ServerArtistRef("x", "Avicii & Nicky Romero")))
        val av = r.idOf("Avicii")
        assertEquals(setOf("1", "2", "3", "4", "5"), r.tracksFor(av))
        assertEquals(setOf("3", "6"), r.tracksFor(r.idOf("Nicky Romero")), "a server 'combined' artist entry is decomposed when its parts are real artists")
        assertEquals(setOf("4"), r.tracksFor(r.idOf("Sebastien Drums")))
        assertEquals(setOf("2"), r.tracksFor(r.idOf("Aloe Blacc")))
        assertEquals(setOf("5"), r.tracksFor(r.idOf("Other Artist")))
        assertNull(r.artistByName("Avicii & Nicky Romero"), "combined entry hidden from browsing")
        assertEquals(6, tracks.size); assertEquals(6, r.titles.size) // each track still exists exactly once
    }

    @Test
    fun structuredOpenSubsonicArtistsAreTrustedFirst() {
        val a = ServerArtistRef("a1", "Artist, With Comma"); val b = ServerArtistRef("b1", "Second")
        val r = resolver.resolve(listOf(t("1", "Song", "Artist, With Comma feat. Second", structured = listOf(a, b))), listOf(a, b))
        assertEquals(setOf("Artist, With Comma", "Second"), r.names())
        val l = r.linksForTrack("1")
        assertTrue(l.all { it.source == EvidenceSource.SERVER_STRUCTURED })
        assertEquals(CreditRole.FEATURED, l.single { it.parsedName == "Second" }.role)
    }

    @Test
    fun lowConfidenceSplitIsSuggestedNotApplied() {
        val r = resolver.resolve(listOf(t("1", "Song", "Salt and Pepper Collective")), emptyList())
        assertEquals(setOf("1"), r.tracksFor(r.idOf("Salt and Pepper Collective")))
        assertTrue(r.suggestions.any { it.kind == SuggestionKind.POSSIBLE_SPLIT })
        assertTrue(r.linksForTrack("1", includeSuggested = true).any { it.status == AssociationStatus.SUGGESTED })
    }

    @Test
    fun compilationAlbumsDoNotCreateVariousArtists() {
        val r = resolver.resolve(listOf(t("1", "a", "X", album = "c1", albumArtist = "Various Artists")), emptyList())
        assertNull(r.artistByName("Various Artists"))
        assertTrue("c1" in r.compilationAlbumIds)
    }

    @Test
    fun missingTrackArtistFallsBackToAlbumArtistWithLowerConfidence() {
        val r = resolver.resolve(listOf(t("1", "a", null, album = "al", albumArtist = "Band")), emptyList())
        val l = r.linksForTrack("1").single()
        assertEquals(EvidenceSource.TRACK_AND_ALBUM_FIELDS, l.source)
        assertTrue(l.confidence < 1.0)
    }

    @Test
    fun corruptOverrideRowsAreSkipped() {
        assertNull(OverrideCodec.decode("bogus"))
        assertNull(OverrideCodec.decode("add_track_artist\u001F1\u001FX\u001FNOT_A_ROLE"))
    }
}
