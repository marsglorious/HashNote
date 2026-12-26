#!/usr/bin/env bash
set -euo pipefail

GRADLE=app/app/build.gradle.kts
DEST=/var/www/d
export JAVA_HOME="${JAVA_HOME:-$(ls -d /nix/store/*openjdk-headless-21*/lib/openjdk | head -1)}"

# ── 1. Bump versionCode ──────────────────────────────────────────────────────
current_code=$(grep -oP 'versionCode = \K[0-9]+' "$GRADLE")
current_name=$(grep -oP 'versionName = "\K[^"]+' "$GRADLE")
new_code=$((current_code + 1))

sed -i "s/versionCode = $current_code/versionCode = $new_code/" "$GRADLE"
echo "versionCode $current_code → $new_code  (versionName $current_name)"

# ── 2. Build ─────────────────────────────────────────────────────────────────
cd app
./gradlew --no-configuration-cache assembleRelease
cd ..

# ── 3. Commit ────────────────────────────────────────────────────────────────
git add "$GRADLE"
git commit -m "Release versionCode $new_code ($current_name)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"

# ── 4. Deploy ────────────────────────────────────────────────────────────────
hash=$(git rev-parse --short HEAD)
apk="hashnote-${current_name}-${hash}.apk"
src="app/app/build/outputs/apk/release/app-release.apk"

# Keep the previous APK as .prev.apk before overwriting
if [[ -f "$DEST/$apk" ]]; then
    cp -f "$DEST/$apk" "$DEST/$apk.prev.apk"
fi

cp "$src" "$DEST/$apk"
# Stable name plus the versioned snapshot. /downloads/ 301s to the /d/ index,
# so the URL the updater accepts is https://georealms.net/d/.
if [[ -f "$DEST/hashnote.apk" ]]; then
    cp -f "$DEST/hashnote.apk" "$DEST/hashnote.prev.apk"
fi
cp "$src" "$DEST/hashnote.apk"
printf '{"version":"%s","versionCode":%d,"url":"https://georealms.net/d/%s"}\n' \
  "$current_name" "$new_code" "$apk" > "$DEST/hashnote-latest.json"

echo "Deployed $apk (versionCode $new_code)"
cat "$DEST/hashnote-latest.json"
