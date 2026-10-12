#!/usr/bin/env bash
# Prints the newest STABLE version of each library straight from the official repositories,
# so dependency versions are verified rather than guessed.
set -u
google=(
  com.android.tools.build:gradle androidx.compose:compose-bom androidx.media3:media3-exoplayer
  androidx.room:room-runtime androidx.work:work-runtime-ktx androidx.datastore:datastore-preferences
  androidx.activity:activity-compose androidx.lifecycle:lifecycle-runtime-compose androidx.navigation:navigation-compose
  androidx.core:core-ktx androidx.compose.material3.adaptive:adaptive androidx.window:window
  androidx.compose.material3:material3-adaptive-navigation-suite androidx.paging:paging-compose
)
central=(
  com.squareup.okhttp3:okhttp org.jetbrains.kotlinx:kotlinx-serialization-json org.jetbrains.kotlinx:kotlinx-coroutines-android
  com.google.devtools.ksp:symbol-processing-api io.coil-kt.coil3:coil-compose io.coil-kt.coil3:coil-network-okhttp
  org.jetbrains.kotlin:compose-compiler-gradle-plugin
)
probe() { # base group:artifact
  local base=$1 ga=$2 g=${2%%:*} a=${2##*:}
  local xml; xml=$(curl -fsSL "$base/${g//.//}/$a/maven-metadata.xml") || { echo "$ga  ERROR"; return; }
  local all; all=$(grep -oP '(?<=<version>)[^<]+' <<<"$xml")
  local stable; stable=$(grep -viE 'alpha|beta|rc|dev|-M[0-9]|snapshot|eap|preview|-pre' <<<"$all" | sort -V | tail -1)
  local newest; newest=$(sort -V <<<"$all" | tail -1)
  printf '%-58s stable=%-14s newest=%s\n' "$ga" "${stable:-none}" "$newest"
}
for x in "${google[@]}"; do probe https://dl.google.com/android/maven2 "$x"; done
for x in "${central[@]}"; do probe https://repo1.maven.org/maven2 "$x"; done
# KSP versions matching the Kotlin version in use
KV=$(grep -oP '(?<=^kotlin = ")[^"]+' gradle/libs.versions.toml)
echo "KSP builds for Kotlin $KV (old scheme) / KSP2 latest:"
curl -fsSL https://repo1.maven.org/maven2/com/google/devtools/ksp/com.google.devtools.ksp.gradle.plugin/maven-metadata.xml \
  | grep -oP '(?<=<version>)[^<]+' | grep -viE 'beta|rc|alpha' | sort -V | tail -5
