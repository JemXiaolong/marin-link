#!/usr/bin/env bash
# Publish the current commit as a GitHub release the installed apps update from: the signed
# APK plus update.json (version, file name, size, sha256), as Odoo Companion does.
#   tools/release.sh [--notes "text"]
set -euo pipefail
cd "$(dirname "$0")/.."

REPO=JemXiaolong/marin-link
notes=""
[[ "${1:-}" == "--notes" ]] && notes="${2:-}"

[[ -f keystore.properties ]] || { echo "keystore.properties is missing: a release must be signed" >&2; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo "uncommitted changes: release a commit" >&2; exit 1; }
commit=$(git rev-parse HEAD)
[[ -n "$(git branch -r --contains "$commit")" ]] || { echo "commit $commit is not pushed" >&2; exit 1; }

code=$(sed -n 's/^ *versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
name=$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts)
tag="v$name"
if gh release view "$tag" -R "$REPO" >/dev/null 2>&1; then
    echo "release $tag already exists: raise versionCode and versionName" >&2; exit 1
fi
published=$(gh release download -R "$REPO" -p update.json -O - 2>/dev/null \
    | sed -n 's/.*"version_code": *\([0-9]*\).*/\1/p' || true)
if [[ -n "$published" && "$code" -le "$published" ]]; then
    echo "versionCode $code is not above the published $published" >&2; exit 1
fi

./gradlew assembleRelease
built=app/build/outputs/apk/release/app-release.apk
out=build/release
mkdir -p "$out"
apk="marin-link-$code.apk"
cp "$built" "$out/$apk"
sha=$(sha256sum "$out/$apk" | cut -d' ' -f1)
size=$(stat -c %s "$out/$apk")
printf '{"version_code":%s,"version_name":"%s","apk":"%s","sha256":"%s","size":%s}\n' \
    "$code" "$name" "$apk" "$sha" "$size" > "$out/update.json"

gh release create "$tag" -R "$REPO" --target "$commit" --title "Marin Link $name" \
    --notes "${notes:-Marin Link $name (versionCode $code)}" "$out/$apk" "$out/update.json"
echo "published $tag: $apk ($size bytes, sha256 $sha)"
