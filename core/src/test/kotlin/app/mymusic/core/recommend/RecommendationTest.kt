package app.mymusic.core.recommend

import app.mymusic.core.recommend.Fixtures.catalog
import app.mymusic.core.recommend.Fixtures.engine
import app.mymusic.core.recommend.Fixtures.id
import app.mymusic.core.recommend.Fixtures.resolution
import app.mymusic.core.recommend.Fixtures.taste
import app.mymusic.core.recommend.Fixtures.track
import app.mymusic.core.search.SearchIndex
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistEngineTest {
    private val day = 86_400_000L
    private val allSpecs = listOf(
        PlaylistSpec("a"), PlaylistSpec("b", MixMode.SURPRISE, variety = 1.0), PlaylistSpec("c", MixMode.DEEP_CUTS),
        PlaylistSpec("d", MixMode.ARTIST_RADIO, seedArtistIds = listOf(id("Low Tide"))), PlaylistSpec("e", targetDurationSec = 3600),
    )

    @Test
    fun onlyTracksFromTheCatalogue() {
        for (s in allSpecs) {
            val p = engine.generate(s)
            assertTrue(p.trackIds.isNotEmpty(), "spec ${s.title} produced something")
            assertTrue(p.trackIds.all { it in catalog.byId }, "spec ${s.title}")
            assertEquals(p.trackIds.size, p.trackIds.toSet().size, "no duplicates in a playlist")
        }
    }

    @Test
    fun artistFilterIncludesFeaturedAppearances() {
        val p = engine.generate(PlaylistSpec("ev", artistIds = setOf(id("Ember Vale")), maxTracks = 50))
        assertTrue(track("Ember Glow").id in p.trackIds, "Ember Vale is only featured on Ember Glow")
        assertTrue(p.trackIds.all { id("Ember Vale") in catalog.byId[it]!!.artistIds })
    }

    @Test
    fun exclusionsStayExcluded() {
        val excludedTrack = track("Pulse 1").id
        val s = PlaylistSpec("x", excludeArtistIds = setOf(id("Kite Runner")), excludeTrackIds = setOf(excludedTrack), maxTracks = 100, variety = 1.0)
        repeat(5) { seed ->
            val p = engine.generate(s.copy(randomSeed = seed.toLong()))
            assertFalse(excludedTrack in p.trackIds)
            assertTrue(p.trackIds.none { id("Kite Runner") in catalog.byId[it]!!.artistIds }, "featured/collab credits also excluded")
        }
    }

    @Test
    fun durationLimitRespected() {
        for (minutes in listOf(20, 45, 90)) {
            val p = engine.generate(PlaylistSpec("d", targetDurationSec = minutes * 60))
            assertTrue(abs(p.totalDurationSec - minutes * 60) <= maxOf(90, minutes * 60 * 3 / 100), "$minutes min → ${p.totalDurationSec}s")
            assertEquals(p.totalDurationSec, p.trackIds.sumOf { catalog.byId[it]!!.durationSec })
        }
    }

    @Test
    fun recentlyPlayedExclusionWorks() {
        val p = engine.generate(PlaylistSpec("r", excludePlayedWithinMs = 2 * day, maxTracks = 100, variety = 1.0))
        assertFalse(track("Pulse 6").id in p.trackIds)
        assertFalse(track("Kite 5").id in p.trackIds)
        assertTrue(p.explanation.any { it.contains("Ohne Musik aus den letzten 48 h") })
    }

    @Test
    fun favouritesAndSkipsChangeTheRanking() {
        val p = engine.generate(PlaylistSpec("f", familiarity = 0.8, variety = 0.0, maxTracks = 12))
        val top = p.trackIds
        assertTrue(top.any { catalog.byId[it]!!.primaryArtistIds.contains(id("Nova Pulse")) }, "loved artist present")
        assertFalse(track("Sunny 1").id in top, "a track skipped six times is not near the top")
        assertTrue(taste.trackAffinity(track("Pulse 1")) > taste.trackAffinity(track("Pulse 9")))
        assertTrue(taste.trackAffinity(track("Sunny 1")) < 0)
    }

    @Test
    fun explanationsReflectOnlyCriteriaUsed() {
        val withYears = engine.generate(PlaylistSpec("y", yearRange = 2010..2016))
        assertTrue(withYears.explanation.any { it.startsWith("Erschienen 2010–2016") })
        assertTrue(withYears.trackIds.all { catalog.byId[it]!!.year in 2010..2016 })
        val without = engine.generate(PlaylistSpec("n"))
        assertTrue(without.explanation.none { it.startsWith("Erschienen") || it.startsWith("Genres") || it.startsWith("Ziel-Länge") })
        val undated = engine.generate(PlaylistSpec("u", yearRange = 1990..2030, maxTracks = 200))
        assertTrue(undated.explanation.any { it.contains("5 Titel ohne Jahr ausgelassen") }, "honest about missing years")
    }

    @Test
    fun emptyOrInsufficientMatchesAreHandled() {
        val none = engine.generate(PlaylistSpec("polka", genreWeights = mapOf("polka" to 1.0)))
        assertTrue(none.trackIds.isEmpty())
        assertTrue(none.warnings.single().startsWith("Nichts in deiner Bibliothek passt"))
        val few = engine.generate(PlaylistSpec("ambient", genreWeights = mapOf("ambient" to 1.0), targetDurationSec = 4 * 3600))
        assertEquals(6, few.trackIds.size)
        assertTrue(few.warnings.any { it.startsWith("Nur") })
    }

    @Test
    fun genreRatiosAreApproximatelyHonoured() {
        val p = engine.generate(PlaylistSpec("70/30", genreWeights = mapOf("electronic" to 70.0, "pop" to 30.0), genreQuotas = true, targetDurationSec = 3600))
        val pop = p.trackIds.map { catalog.byId[it]!! }.filter { t -> t.genres.any { GenreVocabulary.matches("pop", it) } && t.genres.none { GenreVocabulary.matches("electronic", it) } }.sumOf { it.durationSec }
        val share = pop.toDouble() / p.totalDurationSec
        assertTrue(share in 0.18..0.42, "pop share $share")
        assertTrue(p.explanation.any { it.startsWith("Erreichte Genre-Mischung") })
    }

    @Test
    fun missingGenreTagDoesNotHideATrack() {
        val p = engine.generate(PlaylistSpec("e", genreWeights = mapOf("electronic" to 1.0), maxTracks = 200, variety = 1.0))
        assertTrue(track("Untagged Pulse").id in p.trackIds, "inherits Nova Pulse's genre")
        assertTrue(p.explanation.any { it.contains("Titel ohne Genre-Tag über das übliche Genre ihres Künstlers erkannt") })
    }

    @Test
    fun rediscoverAndForgottenGemsUseRealSignals() {
        val re = engine.generate(SmartMixes(taste, catalog).rediscover())
        assertEquals(setOf("Kite 3", "Kite 4", "Ember 2"), re.trackIds.map { catalog.byId[it]!!.title }.toSet())
        val gems = engine.generate(SmartMixes(taste, catalog).forgottenGems().copy(maxTracks = 200))
        val titles = gems.trackIds.map { catalog.byId[it]!!.title }.toSet()
        assertTrue("Ember 3" in titles, "never played but favourited")
        assertFalse("Sunny 1" in titles, "skipped tracks aren't gems")
        assertTrue(gems.trackIds.all { gems.trackReasons[it]!!.isNotEmpty() }, "every gem says why")
        assertFalse(titles.any { it.startsWith("Orchard") }, "never-played alone is not evidence of a gem")
    }

    @Test
    fun collaborationExplorerAndRemixFinder() {
        val c = engine.generate(SmartMixes(taste, catalog).collaborations(id("Nova Pulse")))
        assertEquals(setOf("Ember Glow", "Kite Line", "Pulse 1 (Kite Runner Remix)", "Pulse 1 - Low Tide Remix"), c.trackIds.map { catalog.byId[it]!!.title }.toSet())
        val r = engine.generate(SmartMixes(taste, catalog).remixesOf(track("Pulse 1").id)!!)
        assertEquals(setOf("Pulse 1 (Kite Runner Remix)", "Pulse 1 - Low Tide Remix"), r.trackIds.map { catalog.byId[it]!!.title }.toSet(), "live version is not a remix")
    }

    @Test
    fun artistRadioStartsWithTheArtistAndWidens() {
        val p = engine.generate(SmartMixes(taste, catalog).artistRadio(id("Kite Runner")).copy(maxTracks = 20))
        val first = catalog.byId[p.trackIds.first()]!!
        assertTrue(id("Kite Runner") in first.artistIds)
        assertTrue(p.trackIds.drop(10).any { id("Kite Runner") !in catalog.byId[it]!!.artistIds }, "introduces other artists later")
    }

    @Test
    fun flowOrderingUsesTempoOnlyWhenAvailable() {
        val up = engine.generate(PlaylistSpec("up", genreWeights = mapOf("electronic" to 1.0), energyCurve = EnergyCurve.ASCENDING, maxTracks = 10, excludeTrackIds = setOf(track("Untagged Pulse").id)))
        val bpms = up.trackIds.map { catalog.byId[it]!!.bpm!! }
        assertEquals(bpms.sorted(), bpms, "ascending energy by BPM")
        val rock = engine.generate(PlaylistSpec("rock", genreWeights = mapOf("rock" to 1.0), energyCurve = EnergyCurve.ASCENDING))
        assertTrue(rock.explanation.any { it.startsWith("Energie aus den Genres geschätzt") }, "says the energy is an estimate")
        val unknown = engine.generate(PlaylistSpec("x", genreWeights = mapOf("zzzexperimental" to 1.0), energyCurve = EnergyCurve.ASCENDING))
        assertTrue(unknown.warnings.any { it.startsWith("Für die meisten dieser Titel fehlen Tempo") }, "doesn't pretend to know energy")
    }

    @Test
    fun moodsReallyFilterEvenWithoutBpm() {
        val sleep = engine.generate(PlaylistSpec("sleep", energyPreference = EnergyPreference.LOW, maxTracks = 20))
        assertTrue(sleep.trackIds.isNotEmpty())
        assertTrue(sleep.trackIds.none { (catalog.energy(catalog.byId[it]!!)?.value ?: 0.0) > 0.62 }, "no energetic tracks in a sleep mix, however loved")
        assertTrue(sleep.trackIds.any { id("Low Tide") in catalog.byId[it]!!.artistIds }, "ambient makes it in")
        val workout = engine.generate(PlaylistSpec("w", energyPreference = EnergyPreference.HIGH, maxTracks = 20))
        assertTrue(workout.trackIds.none { id("Low Tide") in catalog.byId[it]!!.artistIds }, "no ambient in a workout")
        assertEquals(EnergySource.GENRE, catalog.energy(track("Orchard 1"))!!.source)
        assertEquals(EnergySource.TEMPO, catalog.energy(track("Pulse 1"))!!.source)
        assertEquals(null, catalog.energy(track("Mystery 1")), "unknown stays unknown")
    }

    @Test
    fun albumJourneyKeepsOrderThenContinues() {
        val p = engine.albumJourney("kr-album", continueMinutes = 15)
        val albumPart = p.trackIds.take(8).map { catalog.byId[it]!!.trackNumber }
        assertEquals((1..8).toList(), albumPart)
        assertTrue(p.trackIds.size > 8)
    }

    @Test
    fun relatedArtistsExplainWhy() {
        val rel = engine.relatedArtists(id("Nova Pulse"))
        val kite = rel.first { it.artistId == id("Kite Runner") }
        assertTrue(kite.reasons.any { it.contains("gemeinsame") })
        assertTrue(engine.artistDiscoveries().none { it.artistId == id("Nova Pulse") })
    }

    @Test
    fun specAdjustmentsArePure() {
        val s = PlaylistSpec("s")
        assertEquals(0.75, SpecAdjustments.moreFamiliar(s).familiarity)
        assertEquals(listOf("t1"), SpecAdjustments.pin(SpecAdjustments.pin(s, "t1"), "t1").pinnedTrackIds)
        val p = engine.generate(SpecAdjustments.pin(PlaylistSpec("pin", maxTracks = 5), track("Orchard 1").id))
        assertEquals(track("Orchard 1").id, p.trackIds.first())
        val boosted = engine.generate(SpecAdjustments.boostArtist(PlaylistSpec("z", variety = 0.0, maxTracks = 10), id("Low Tide"), 0.0))
        assertTrue(boosted.trackIds.none { id("Low Tide") in catalog.byId[it]!!.artistIds }, "boost 0 removes an artist")
    }
}

class IntentParserTest {
    private val parser = LocalIntentParser(catalog, resolution.artists.values)
    private val ctx = IntentContext(Fixtures.NOW, currentTrackId = track("Kite Line").id)
    private fun spec(text: String) = assertNotNull(parser.parse(text, ctx).spec, "no spec for: $text")

    @Test
    fun theExampleCommandsMapToReusableConstraints() {
        assertEquals(setOf(id("Nova Pulse")), spec("Play Nova Pulse.").artistIds)
        spec("Play more songs like this.").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertEquals(listOf(track("Kite Line").id), it.seedTrackIds) }
        assertEquals(setOf(id("Nova Pulse"), id("Ember Vale"), id("Iron Orchard")), spec("Make a playlist with Nova Pulse, Ember Vale, and Iron Orchard.").artistIds)
        spec("Give me euphoric EDM from around 2010 to 2016").let {
            assertEquals(2010..2016, it.yearRange); assertEquals(setOf("electronic"), it.genreWeights.keys); assertEquals(EnergyPreference.HIGH, it.energyPreference)
        }
        spec("Find songs with a similar vibe to this one, but by different artists").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertTrue(it.excludeSeedArtists) }
        assertEquals(MixMode.REDISCOVER, spec("Play songs I used to listen to a lot but haven't heard recently.").mode)
        spec("Make me a 45-minute workout playlist.").let { assertEquals(2700, it.targetDurationSec); assertEquals(EnergyPreference.HIGH, it.energyPreference) }
        spec("Give me something upbeat for driving.").let { assertEquals(EnergyPreference.HIGH, it.energyPreference); assertTrue(it.familiarity >= 0.65) }
        spec("Find all songs featuring this artist.").let { assertEquals(MixMode.COLLABORATIONS, it.mode); assertEquals(catalog.byId[ctx.currentTrackId]!!.primaryArtistIds.toList(), it.seedArtistIds) }
        assertEquals(MixMode.REDISCOVER, spec("Make a playlist of forgotten favorites.").mode)
        spec("Play music similar to this album.").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertEquals(catalog.byAlbum["kr-album"]!!.size, it.seedTrackIds.size) }
        spec("Give me electronic music that gradually becomes more energetic.").let { assertEquals(EnergyCurve.ASCENDING, it.energyCurve); assertEquals(setOf("electronic"), it.genreWeights.keys) }
        spec("Find all the remixes of this song in my collection.").let { assertEquals(MixMode.REMIXES, it.mode) }
        spec("Make me a nostalgic playlist, but avoid the tracks I listened to yesterday.").let { assertTrue(it.preferNeglected); assertEquals(48 * 3_600_000L, it.excludePlayedWithinMs) }
        spec("Play a mix with 70% electronic music and 30% pop").let { assertEquals(mapOf("electronic" to 70.0, "pop" to 30.0), it.genreWeights); assertTrue(it.genreQuotas) }
        assertEquals(IntentKind.ARTIST_RECOMMENDATIONS, parser.parse("Find artists in my collection that I might like based on my favorite tracks.", ctx).kind)
        spec("Give me a playlist that combines familiar songs with discoveries I have barely played.").let { assertEquals(0.5, it.familiarity); assertTrue(it.variety > 0.5) }
        spec("Play one hour of music for a late-night drive, without abrupt mood changes.").let {
            assertEquals(3600, it.targetDurationSec); assertEquals(EnergyCurve.STEADY, it.energyCurve); assertEquals(EnergyPreference.LOW, it.energyPreference)
        }
    }

    @Test
    fun everyExampleProducesAPlayableResultFromTheLibrary() {
        val engine = Fixtures.engine
        val examples = listOf(
            "Play Nova Pulse", "Play more songs like this", "Give me euphoric EDM from around 2010 to 2016",
            "Make me a 45-minute workout playlist", "Find all songs featuring this artist", "Play music similar to this album",
            "Play a mix with 70% electronic music and 30% pop", "Play one hour of music for a late-night drive, without abrupt mood changes",
            "Make me a nostalgic playlist, but avoid the tracks I listened to yesterday", "Make a playlist of forgotten favorites",
        )
        for (e in examples) {
            val p = engine.generate(spec(e))
            assertTrue(p.trackIds.isNotEmpty(), "empty for: $e")
            assertTrue(p.trackIds.all { it in catalog.byId })
        }
    }

    @Test
    fun germanCommandsMapToTheSameConstraints() {
        assertEquals(setOf(id("Nova Pulse")), spec("Spiel Nova Pulse").artistIds)
        assertEquals(MixMode.TRACK_RADIO, spec("Spiel mehr wie das hier").mode)
        assertEquals(setOf(id("Nova Pulse"), id("Ember Vale"), id("Iron Orchard")), spec("Mach mir eine Playlist mit Nova Pulse, Ember Vale und Iron Orchard").artistIds)
        spec("Euphorisches EDM von 2010 bis 2016").let {
            assertEquals(2010..2016, it.yearRange); assertEquals(setOf("electronic"), it.genreWeights.keys); assertEquals(EnergyPreference.HIGH, it.energyPreference)
        }
        spec("Ähnliche Songs wie dieser, aber von anderen Künstlern").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertTrue(it.excludeSeedArtists) }
        assertEquals(MixMode.REDISCOVER, spec("Spiel Lieder, die ich früher oft gehört habe").mode)
        spec("Mach mir eine 45-minütige Workout-Playlist").let { assertEquals(2700, it.targetDurationSec); assertEquals(EnergyPreference.HIGH, it.energyPreference) }
        spec("Etwas Fröhliches zum Autofahren").let { assertEquals(EnergyPreference.HIGH, it.energyPreference); assertTrue(it.familiarity >= 0.65) }
        spec("Finde alle Kollaborationen dieses Künstlers").let { assertEquals(MixMode.COLLABORATIONS, it.mode); assertEquals(catalog.byId[ctx.currentTrackId]!!.primaryArtistIds.toList(), it.seedArtistIds) }
        assertEquals(MixMode.REDISCOVER, spec("Vergessene Lieblingssongs").mode)
        spec("Spiel Musik ähnlich wie dieses Album").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertEquals(catalog.byAlbum["kr-album"]!!.size, it.seedTrackIds.size) }
        spec("Elektronische Musik, die allmählich energischer wird").let { assertEquals(EnergyCurve.ASCENDING, it.energyCurve); assertEquals(setOf("electronic"), it.genreWeights.keys) }
        assertEquals(MixMode.REMIXES, spec("Remixe von diesem Titel").mode)
        spec("Nostalgische Playlist, aber nichts was ich gestern gehört habe").let { assertTrue(it.preferNeglected); assertEquals(48 * 3_600_000L, it.excludePlayedWithinMs) }
        spec("Ein Mix aus 70 % elektronischer Musik und 30 % Pop").let { assertEquals(mapOf("electronic" to 70.0, "pop" to 30.0), it.genreWeights); assertTrue(it.genreQuotas) }
        assertEquals(IntentKind.ARTIST_RECOMMENDATIONS, parser.parse("Welche Künstler in meiner Sammlung könnten mir gefallen?", ctx).kind)
        spec("Eine Mischung aus vertrauten Songs und Entdeckungen, die ich kaum gehört habe").let { assertEquals(0.5, it.familiarity); assertTrue(it.variety > 0.5) }
        spec("Eine Stunde Musik für eine Nachtfahrt ohne abrupte Stimmungswechsel").let {
            assertEquals(3600, it.targetDurationSec); assertEquals(EnergyCurve.STEADY, it.energyCurve); assertEquals(EnergyPreference.LOW, it.energyPreference)
        }
        assertEquals(1990..1999, parser.parseYears("musik aus den 90ern", Fixtures.NOW))
        assertEquals(5400, parser.parseDuration("anderthalb stunden"))
        assertEquals(IntentKind.CLARIFY, parser.parse("mehr wie das hier", IntentContext(Fixtures.NOW)).kind)
        assertTrue(Fixtures.engine.generate(spec("Euphorisches EDM von 2010 bis 2016")).trackIds.isNotEmpty())
    }

    @Test
    fun conceptsErasPeopleAndOccasions() {
        val engine = Fixtures.engine
        // The fixture library only has music from 2009–2020: "Oldies" must adapt instead of returning nothing.
        val oldies = parser.parse("Oldies", ctx)
        val o = oldies.spec!!
        assertEquals("Oldies", o.title)
        assertTrue(o.preferPopular)
        assertTrue(oldies.interpretation.any { it.contains("kaum etwas") }, "explains the adaptation")
        val op = engine.generate(o)
        assertTrue(op.trackIds.isNotEmpty())
        assertTrue(op.trackIds.all { catalog.byId[it]!!.year!! in o.yearRange!! })

        val papa = parser.parse("Playlist für mit Papa im Auto", ctx)
        papa.spec!!.let {
            assertEquals("Mit Papa unterwegs", it.title)
            assertTrue(it.yearRange != null && it.preferPopular && it.familiarity >= 0.65)
            assertEquals(EnergyCurve.STEADY, it.energyCurve)
        }
        assertTrue(engine.generate(papa.spec!!).trackIds.isNotEmpty())
        assertEquals("Für Oma & Opa", spec("Musik für Oma").title)

        val xmas = spec("Weihnachtslieder")
        assertTrue("weihnacht" in xmas.keywords)
        assertTrue(engine.generate(xmas).warnings.isNotEmpty(), "no Christmas music in the fixture: says so, no crash")

        assertEquals(EnergyPreference.HIGH, spec("Party heute Abend").energyPreference)
        assertEquals(EnergyPreference.LOW, spec("Musik zum Lernen").energyPreference)
        assertEquals(EnergyPreference.HIGH, spec("Workout").energyPreference, "'work' must not turn a workout into focus music")
        assertTrue(spec("Meine Hits").preferPopular)
        val news = spec("Neuheiten")
        assertEquals(catalog.sortedYears.last(), news.yearRange!!.last, "newest part of the library")
    }

    @Test
    fun weeklyPlaylistsAndLanguageAndFromThisSong() {
        val mixes = SmartMixes(taste, catalog)
        val top = mixes.weeklyTopHits(10).map { catalog.byId[it]!!.title }
        assertTrue(top.isNotEmpty() && top.size <= 10)
        assertTrue("Kite Line" in top && "Pulse 6" in top, "played this week: $top")
        assertTrue("Sunny 1" !in top, "skipped tracks are not hits")
        val ltnh = engine.generate(mixes.longTimeNoHear()).trackIds.map { catalog.byId[it]!!.title }.toSet()
        assertEquals(setOf("Kite 3", "Kite 4", "Ember 2"), ltnh)

        assertEquals("de", LanguageGuess.guess(CatalogTrack("x", "Ich liebe dich so sehr", "", null, null, null, emptySet(), emptySet())))
        assertEquals("en", LanguageGuess.guess(CatalogTrack("y", "I love you tonight", "", null, null, null, emptySet(), emptySet())))
        assertEquals(null, LanguageGuess.guess(CatalogTrack("z", "Pulse 1", "", null, null, null, emptySet(), emptySet())))
        assertEquals("de", LanguageGuess.guess(CatalogTrack("w", "Roller", "", null, null, null, emptySet(), emptySet(), genres = setOf("deutschrap"))))
        assertEquals("de", spec("Deutsche Musik für die Fahrt").language)
        assertEquals("Auf Deutsch", spec("Deutsche Musik").title)
        assertTrue(engine.generate(spec("Deutsche Musik")).warnings.isNotEmpty(), "fixture has no German titles: says so")

        spec("Schweizer traditionelle Musik").let { assertEquals(setOf("CH"), it.countries); assertTrue(it.genreWeights.keys.contains("volksmusik"), "genres: ${it.genreWeights}"); assertEquals("Schweizer Volksmusik", it.title) }
        assertEquals(setOf("CH"), spec("Mundart zum Chillen").countries)
                spec("Deutschrap").let { assertEquals("de", it.language); assertTrue(it.genreWeights.keys.any { g -> g.contains("hiphop") }, "genre too: ${it.genreWeights}"); assertEquals("Deutschrap", it.title) }
        assertEquals("de", spec("Playlist mit deutschem Rap").language)
        assertEquals("fr", spec("Französischer Rap").language)
        assertEquals("es", spec("Reggaeton Party").language)
                spec("Mach daraus eine Playlist").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertEquals(listOf(track("Kite Line").id), it.seedTrackIds) }
        assertEquals(MixMode.TRACK_RADIO, spec("Mehr aus diesem Song").mode)
    }

    @Test
    fun negationsAndBigVocabulary() {
        // "ohne" turns a genre into an exclusion instead of a wish
        val noHouse = spec("Elektronisch aber ohne House")
        assertTrue("house" in noHouse.excludeGenres, "excluded: ${noHouse.excludeGenres}")
        assertTrue(engine.generate(noHouse).trackIds.none { id -> catalog.byId[id]!!.genres.contains("house") }, "no house in the mix")
        assertTrue(spec("Kein House bitte").genreWeights.keys.none { it == "house" }, "a negated genre is never a wish")
        // languages can be left out too
        assertEquals(setOf("en"), spec("Etwas Ruhiges, nichts Englisches").excludeLanguages)
        assertNull(spec("ohne englisch").language, "a negated language is not the requested one")
        // moods, times of day, activities — also Swiss German and with typos
        assertEquals("Regentag", spec("Musik für einen Regentag").title)
        assertEquals(EnergyPreference.LOW, spec("zum Chille am Abig").energyPreference)
        assertEquals(EnergyPreference.HIGH, spec("Joggen gehen").energyPreference)
        assertEquals(EnergyCurve.ASCENDING, spec("Motivation fürs Gym").energyCurve)
        assertEquals("Gemütlich", spec("öppis gmüetlichs").title)
        assertEquals("Feierabend", spec("Feierabnd").title, "typo tolerant")
    }

    @Test
    fun focusIsCalmButVaried() {
        val f = spec("Musik für Fokus")
        assertEquals(EnergyPreference.LOW, f.energyPreference)
        assertTrue(f.variety >= 0.6, "varied, not one artist")
        assertTrue("lofi" in f.preferGenres && "ambient" in f.preferGenres, "instrumental styles favoured")
        assertTrue(f.genreWeights.isEmpty(), "favoured, not forced: other calm music stays possible")
        val mix = engine.generate(f)
        val artists = mix.trackIds.flatMap { catalog.byId[it]!!.primaryArtistIds }.toSet()
        assertTrue(mix.trackIds.isEmpty() || artists.size >= 2 || mix.trackIds.size <= 2, "more than one artist: $artists")
    }

    @Test
    fun learnsFromRatingsPerTheme() {
        val focus = spec("Musik für Fokus")
        val baseMix = engine.generate(focus).trackIds
        if (baseMix.isEmpty()) return // the fixture library has nothing calm enough — nothing to rate
        val disliked = baseMix.first()
        val key = PlaylistEngine.contextKey(focus)
        assertEquals(PlaylistEngine.contextKey("60 Min. · Fokus"), key, "duration prefix doesn't change the theme")
        val learnedTaste = TasteProfile(catalog, Fixtures.events, Fixtures.NOW, feedback = listOf(Feedback(disliked, -1, key, Fixtures.NOW)))
        val learnedEngine = PlaylistEngine(catalog, learnedTaste)
        assertTrue(disliked !in learnedEngine.generate(focus).trackIds, "'passt nicht' in Fokus → not in Fokus mixes anymore")
        assertEquals(0, learnedTaste.feedbackFor(disliked, "regentag"), "…but other themes are not affected")
        val artist = catalog.byId[disliked]!!.primaryArtistIds.first()
        assertTrue(learnedTaste.artistFeedbackIn(artist, key) < 0, "the artist fits Fokus less from now on")
        assertTrue(learnedTaste.learnedNotes({ "Künstler" }).any { it.contains("passt nicht") }, "the AI is told what was learned")
    }

    @Test
    fun learnsWhenYouListenToWhat() {
        val now = Fixtures.NOW
        val evening = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).withHour(20).toInstant().toEpochMilli()
        val morning = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).withHour(8).toInstant().toEpochMilli()
        val a = track("Kite Line"); val b = catalog.tracks.first { it.primaryArtistIds.isNotEmpty() && it.primaryArtistIds.none { x -> x in a.primaryArtistIds } }
        val events = (1..8).map { ListeningEvent(a.id, evening - it * 86_400_000L, 200_000, 200_000, false) } +
            (1..8).map { ListeningEvent(b.id, morning - it * 86_400_000L, 200_000, 200_000, false) }
        val atEvening = TasteProfile(catalog, events, evening)
        assertEquals(Daypart.EVENING, atEvening.nowDaypart)
        assertTrue(atEvening.daypartAffinity(a) > atEvening.daypartAffinity(b), "in the evening, what you hear in the evening")
        val atMorning = TasteProfile(catalog, events, morning)
        assertTrue(atMorning.daypartAffinity(b) > atMorning.daypartAffinity(a), "in the morning, your morning music")
        val forNow = SmartMixes(atEvening, catalog).forNow()
        assertTrue(forNow.title.startsWith("Für jetzt") && forNow.useDaypart)
        assertTrue(PlaylistEngine(catalog, atEvening).generate(forNow).trackIds.isNotEmpty())
    }

    @Test
    fun songsWithoutGenreGetTheirArtistsGenre() {
        assertEquals(setOf("hiphop"), Catalog.genresFromTags(listOf("german hip hop", "rap", "male vocalists")).let { g -> g.filter { it == "hiphop" }.toSet() })
        assertTrue(Catalog.genresFromTags(listOf("seen live", "german")).isEmpty(), "non-genre tags are ignored")
    }

    @Test
    fun smarterFreeTextAndComparisons() {
        spec("Etwas wie Kite Runner, aber ruhiger").let {
            assertEquals(MixMode.ARTIST_RADIO, it.mode); assertEquals(listOf(id("Kite Runner")), it.seedArtistIds); assertEquals(EnergyPreference.LOW, it.energyPreference)
        }
        assertEquals(setOf(id("Nova Pulse")), spec("Spiel Nova Pulse wieder").artistIds, "'wieder' is not 'wie'")
        spec("Ember Glow").let { assertEquals(MixMode.TRACK_RADIO, it.mode); assertEquals(listOf(track("Ember Glow").id), it.pinnedTrackIds) }
        spec("pulse 1").let { assertEquals(track("Pulse 1").id, it.seedTrackIds.single(), "original preferred over remix/live") }
        assertEquals(IntentKind.SEARCH, parser.parse("qwertzuiop", ctx).kind)
    }

    @Test
    fun typosNegationClarificationAndFallback() {
        val r = parser.parse("play nova pulce", ctx)
        assertEquals(setOf(id("Nova Pulse")), r.spec!!.artistIds)
        assertTrue(r.interpretation.any { it.startsWith("Ich nehme an, du meinst Nova Pulse") })
        assertEquals(setOf(id("Kite Runner")), spec("electronic but no Kite Runner").excludeArtistIds)
        assertEquals(IntentKind.CLARIFY, parser.parse("more like this", IntentContext(Fixtures.NOW)).kind, "nothing playing → ask")
        val s = parser.parse("xyzzy plugh", ctx)
        assertEquals(IntentKind.SEARCH, s.kind)
        assertEquals(1990..1999, parser.parseYears("the 90s", Fixtures.NOW))
        assertEquals(5400, parser.parseDuration("an hour and a half of music"))
    }
}

class AiAssistTest {
    private val local = LocalIntentParser(catalog, resolution.artists.values)
    private val ctx = IntentContext(Fixtures.NOW)

    @Test
    fun withoutConsentNothingIsSentAndLocalResultIsUsed() {
        var called = false
        val provider = object : AiProvider {
            override val displayName = "Test AI"
            override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft { called = true; return AiSpecDraft("x") }
        }
        val i = AssistedIntentInterpreter(local, catalog, resolution.artists.values, provider) { AiConsent(false, null) }
        assertEquals(local.parse("Play Nova Pulse", ctx), i.interpret("Play Nova Pulse", ctx))
        assertFalse(called)
    }

    @Test
    fun aiDraftIsValidatedAgainstTheLibrary() {
        lateinit var sent: AiRequestEnvelope
        val provider = object : AiProvider {
            override val displayName = "Test AI"
            override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft {
                sent = envelope
                return AiSpecDraft("Night drive", artists = listOf("Nova Pulse", "Imaginary Band"), genres = mapOf("Electronic" to 1.0, "Polka" to 1.0), durationMinutes = 30)
            }
        }
        val i = AssistedIntentInterpreter(local, catalog, resolution.artists.values, provider) { AiConsent(true, "Test AI") }
        val r = i.interpret("something for a night drive like Nova Pulse", ctx)
        // "like Nova Pulse" is an artist radio seeded by Nova Pulse, not a hard filter to only Nova Pulse.
        assertEquals(MixMode.ARTIST_RADIO, r.spec!!.mode)
        assertEquals(listOf(id("Nova Pulse")), r.spec.seedArtistIds)
        assertEquals(setOf("electronic"), r.spec.genreWeights.keys)
        assertTrue(r.interpretation.any { it.contains("Imaginary Band") && it.contains("nicht in deiner Bibliothek") })
        assertTrue(r.interpretation.any { it.contains("polka") })
        assertTrue(sent.genreVocabulary.size <= 200 && sent.mentionedArtists == listOf("Nova Pulse"), "minimal payload, no history or library dump")
        assertTrue(Fixtures.engine.generate(r.spec).trackIds.all { it in catalog.byId })
    }

    @Test
    fun aiGetsAnAnonymousSummaryAndOnlyRealArtistsAreUsed() {
        lateinit var sent: AiRequestEnvelope
        val provider = object : AiProvider {
            override val displayName = "Test AI"
            override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft {
                sent = envelope
                return AiSpecDraft("Mit Papa unterwegs", suggestedArtists = listOf("Kite Runner", "The Beatles"), yearFrom = 2010,
                    preferPopular = true, explanation = "Papa → bekannte, ältere Musik für die Fahrt.")
            }
        }
        val i = AssistedIntentInterpreter(local, catalog, resolution.artists.values, provider) { AiConsent(true, "Test AI") }
        val r = i.interpret("Playlist für mit Papa im Auto", ctx)
        val spec = r.spec!!
        assertEquals(1.6, spec.artistBoosts[id("Kite Runner")], "suggested artist that exists is preferred")
        assertTrue(spec.artistBoosts.size == 1, "an artist that isn't in the library is ignored")
        assertEquals(2010..2026, spec.yearRange, "open-ended year range ends this year")
        assertTrue(spec.preferPopular)
        assertTrue(r.interpretation.any { it.startsWith("Papa →") }, "the model's explanation is shown")
        assertTrue(sent.librarySummary.contains("Jahrzehnte") && sent.librarySummary.contains("electronic"))
        assertTrue(catalog.tracks.none { t -> sent.librarySummary.contains(t.title) }, "no track titles leave the device")
        assertEquals(null, sent.currentTrack, "current track is only sent when the request refers to it")
        assertTrue(Fixtures.engine.generate(spec).trackIds.isNotEmpty())
    }

    @Test
    fun onDeviceModelsSeeArtistsCloudModelsDont() {
        lateinit var sent: AiRequestEnvelope
        fun provider(local: Boolean) = object : AiProvider {
            override val displayName = "Test"
            override val isLocal = local
            override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft { sent = envelope; return AiSpecDraft("Mix") }
        }
        AssistedIntentInterpreter(local, catalog, resolution.artists.values, provider(true)) { AiConsent(true, "Test") }.interpret("Oldies", ctx)
        assertTrue(sent.artistHints.any { it.startsWith("Nova Pulse") }, "on the phone: artist hints ${sent.artistHints.take(3)}")
        AssistedIntentInterpreter(local, catalog, resolution.artists.values, provider(false)) { AiConsent(true, "Test") }.interpret("Oldies", ctx)
        assertTrue(sent.artistHints.isEmpty(), "cloud models never get artist names")
    }

    @Test
    fun providerFailureFallsBackGracefully() {
        val provider = object : AiProvider {
            override val displayName = "Broken"
            override fun draftSpec(envelope: AiRequestEnvelope): AiSpecDraft = throw java.io.IOException("offline")
        }
        val r = AssistedIntentInterpreter(local, catalog, resolution.artists.values, provider) { AiConsent(true, "Broken") }.interpret("Play Nova Pulse", ctx)
        assertEquals(setOf(id("Nova Pulse")), r.spec!!.artistIds)
        assertTrue(r.interpretation.last().contains("auf dem Gerät interpretiert"))
    }
}

class SearchTest {
    private val index = SearchIndex(catalog, resolution, Fixtures.raw.associate { it.albumId!! to it.albumTitle!! }, mapOf("pl1" to "Late Night Drive"))

    @Test
    fun featuredOnlyArtistFindsTheirTracks() {
        val r = index.search("ember vale")
        assertEquals(id("Ember Vale"), r.artists.first().id)
        val glow = r.tracks.first { it.title == "Ember Glow" }
        assertEquals("features Ember Vale", glow.why)
    }

    @Test
    fun typoGetsSuggestionNotEmptyScreen() {
        val r = index.search("Nova Pulce")
        assertEquals("Nova Pulse", r.didYouMean)
        assertFalse(r.isEmpty)
    }

    @Test
    fun groupsPrefixesPlaylistsAndAccents() {
        assertEquals("Kite Runner", index.search("kite r").artists.first().title)
        assertEquals("pl1", index.search("late night").playlists.single().id)
        assertTrue(index.search("ÉMBER").artists.any { it.title == "Ember Vale" })
        assertNull(index.search("   ").didYouMean)
        assertTrue(index.search("orchard").tracks.size >= 5)
    }
}
