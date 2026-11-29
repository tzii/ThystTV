#!/usr/bin/env bash
# Fails if the F-Droid (foss) build contains a Google library or the in-app updater.
#   $1: output of `./gradlew :app:dependencies --configuration fossReleaseRuntimeClasspath`
#   $2: a foss APK
# The full build is allowed all of these; only foss is checked.
set -euo pipefail

deps="$1"
apk="$2"
banned='com\.google\.android\.gms|com\.google\.mlkit|com\.google\.firebase|com\.google\.android\.datatransport|androidx\.media3:media3-cast'

grep -q '^fossReleaseRuntimeClasspath' "$deps" || {
  echo "$deps is not a fossReleaseRuntimeClasspath dependency report" >&2
  exit 1
}
if grep -En "$banned" "$deps" >&2; then
  echo "the foss runtime classpath has a non-free library (lines above)" >&2
  exit 1
fi
echo "PASS foss runtime classpath has no Google library"

# Count rather than grep -q: an early grep exit kills unzip, and pipefail would read that as no match.
classes="$(unzip -p "$apk" 'classes*.dex' | grep -acE 'Lcom/google/(android/gms|mlkit|firebase|android/datatransport)/' || true)"
if [[ "$classes" != "0" ]]; then
  echo "$apk has Google library classes" >&2
  exit 1
fi
echo "PASS foss APK has no Google library classes"

natives="$(unzip -l "$apk" | grep -cE 'lib/[^/]+/lib(translate_jni|language_id_l2c_jni)\.so' || true)"
if [[ "$natives" != "0" ]]; then
  echo "$apk has ML Kit native libraries" >&2
  exit 1
fi
echo "PASS foss APK has no ML Kit native libraries"

aapt2="$(find "${ANDROID_HOME:?ANDROID_HOME is not set}/build-tools" -type f \( -name aapt2 -o -name aapt2.exe \) | sort -V | tail -n 1)"
manifest="$("$aapt2" dump xmltree --file AndroidManifest.xml "$apk")"
for forbidden in REQUEST_INSTALL_PACKAGES UpdateInstallReceiver com.google.android.gms; do
  if grep -q "$forbidden" <<<"$manifest"; then
    echo "$apk manifest still has $forbidden" >&2
    exit 1
  fi
done
echo "PASS foss manifest has no installer permission, updater receiver or Cast metadata"
