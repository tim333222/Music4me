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

# ---- On-device language model: runtimes (Google Maven) and freely downloadable models (Hugging Face)
echo "== LLM runtimes =="
for x in com.google.mediapipe:tasks-genai com.google.ai.edge.litertlm:litertlm-android com.google.ai.edge.litert:litert; do
  probe https://dl.google.com/android/maven2 "$x"
done
echo "== LLM models (gated = needs registration; files with size) =="
for m in litert-community/Qwen2.5-1.5B-Instruct litert-community/Qwen2.5-3B-Instruct litert-community/Qwen3-1.7B litert-community/Qwen3-4B \
         litert-community/Gemma3-1B-IT litert-community/gemma-3n-E2B-it-litert-lm litert-community/Phi-4-mini-instruct \
         litert-community/DeepSeek-R1-Distill-Qwen-1.5B litert-community/SmolLM-1.7B-Instruct litert-community/Llama-3.2-1B-Instruct \
         litert-community/Llama-3.2-3B-Instruct; do
  j=$(curl -fsSL "https://huggingface.co/api/models/$m?blobs=true" 2>/dev/null) || { echo "$m  NOT FOUND"; continue; }
  python3 -c '
import json,sys
d=json.load(sys.stdin); m=sys.argv[1]
files=[(s["rfilename"], s.get("size") or 0) for s in d.get("siblings",[]) if s["rfilename"].endswith((".task",".litertlm",".tflite",".bin"))]
g=d.get("gated"); lic=(d.get("cardData") or {}).get("license")
print(m, " gated=", g, " license=", lic)
for f,sz in files: print(f"    {sz/1e6:8.0f} MB  {f}")
' "$m" <<<"$j"
done

# ---- Public API of LiteRT-LM (read straight from the library, so no guessing)
echo "== LiteRT-LM API =="
V=$(curl -fsSL https://dl.google.com/android/maven2/com/google/ai/edge/litertlm/litertlm-android/maven-metadata.xml | grep -oP '(?<=<version>)[^<]+' | sort -V | tail -1)
mkdir -p /tmp/lm && cd /tmp/lm && curl -fsSL -o l.aar "https://dl.google.com/android/maven2/com/google/ai/edge/litertlm/litertlm-android/$V/litertlm-android-$V.aar" \
  && unzip -oq l.aar classes.jar && unzip -oq classes.jar -d cls \
  && find cls -name '*.class' ! -name '*$*' | sed 's#^cls/##; s#\.class$##; s#/#.#g' | sort > list.txt \
  && echo "version $V, $(wc -l < list.txt) classes" && cat list.txt \
  && for c in $(grep -E '\.(Engine|EngineConfig|Backend|Conversation|ConversationConfig|Message|Content|Contents|SamplerConfig|MessageCallback|Session|SessionConfig|InputData)$' list.txt); do javap -public -cp cls "$c"; done
cd - >/dev/null
echo "== LiteRT-LM nested API =="
cd /tmp/lm 2>/dev/null && for c in 'Contents$Companion' 'Message$Companion' 'Content$Text' 'Backend$CPU' 'Backend$GPU' 'ThinkingConfig' 'ThinkingConfig$Companion' 'Role'; do
  f="cls/com/google/ai/edge/litertlm/$c.class"; [ -f "$f" ] && javap -public -cp cls "com.google.ai.edge.litertlm.$c" | grep -v 'component[0-9]\|copy\|hashCode\|equals' ; done
ls cls/com/google/ai/edge/litertlm/ | grep -E '^(Backend|Content|ThinkingConfig)' ; cd - >/dev/null
