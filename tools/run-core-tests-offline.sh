#!/usr/bin/env bash
# Runs the :core test suite WITHOUT Gradle or Maven (e.g. in a sandbox with no repository access).
# Needs: a JDK 17+ and the Kotlin compiler (kotlinc) on PATH or in $KOTLIN_HOME.
# The shim in tools/local-test-shim stands in for org.junit.jupiter.api.Test; Gradle uses real JUnit.
set -euo pipefail
cd "$(dirname "$0")/.."
KOTLIN_HOME="${KOTLIN_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v kotlinc)")")")}"
OUT="$(mktemp -d)"
"$KOTLIN_HOME/bin/kotlinc" core/src/main/kotlin tools/local-test-shim core/src/test/kotlin \
  -cp "$KOTLIN_HOME/lib/kotlin-test.jar" -d "$OUT/all.jar" -jvm-target 17
mkdir -p /tmp/build
java -Xmx2g -cp "$OUT/all.jar:$KOTLIN_HOME/lib/kotlin-stdlib.jar:$KOTLIN_HOME/lib/kotlin-test.jar" RunnerKt \
  app.mymusic.core.artist.ArtistResolverTest app.mymusic.core.EditionTest app.mymusic.core.LyricsTest \
  app.mymusic.core.SubsonicProtocolTest app.mymusic.core.recommend.PlaylistEngineTest \
  app.mymusic.core.recommend.IntentParserTest app.mymusic.core.recommend.AiAssistTest \
  app.mymusic.core.recommend.SearchTest app.mymusic.core.recommend.RobustnessTest app.mymusic.core.PortabilityTest app.mymusic.core.LyricsMatcherTest app.mymusic.core.PodcastTest app.mymusic.core.SourcePolicyTest app.mymusic.core.SourceSafetyTest app.mymusic.core.LanguageTest app.mymusic.core.ReleaseMatcherTest app.mymusic.core.TrackIdentifierTest app.mymusic.core.SyncTest app.mymusic.core.recommend.MoodTest app.mymusic.core.ScaleTest app.mymusic.core.TracklistTest app.mymusic.core.TidyTest app.mymusic.core.ReviewTest app.mymusic.core.AlbumIdentifierTest app.mymusic.core.ClassicalTest app.mymusic.core.LibraryShapeTest
