#!/usr/bin/env bash
# Build, tag and publish a GitHub release for the current version.
#
# Usage:
#   bash tools/release.sh            # uses VERSION_NAME/VERSION_CODE from build.sh
#   GH_TOKEN_FILE=... GH_REPO=... bash tools/release.sh
#
# Requires:
#   - CHANGELOG.md contains a "## <version>" section (release notes)
#   - working tree clean (commit your changes first with a version bump)
#   - a GitHub token with Contents: Read and write for the target repo
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION=$(grep -m1 '^VERSION_NAME=' build.sh | cut -d= -f2)
TAG="v$VERSION"
REPO="${GH_REPO:-shink10345/UsagePlus}"
TOKEN_FILE="${GH_TOKEN_FILE:-/storage/emulated/0/Download/DSH/gamedock/DSH-GameDock}"
APK="dist/UsagePlus-$VERSION.apk"

[ -f "$TOKEN_FILE" ] || { echo "token file not found: $TOKEN_FILE" >&2; exit 1; }
grep -q "^## $VERSION" CHANGELOG.md || { echo "CHANGELOG.md has no '## $VERSION' section" >&2; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "working tree is not clean; commit first" >&2; exit 1; }

echo "[1/4] build $VERSION"
bash build.sh

if [ "${DRY_RUN:-0}" = "1" ]; then
  echo "[dry-run] tag $TAG, repo $REPO, apk $APK"
  echo "[dry-run] would push main + tag, create release and upload asset"
  exit 0
fi

echo "[2/4] commit/tag"
git tag -a "$TAG" -m "UsagePlus $VERSION" 2>/dev/null || echo "tag $TAG already exists"

CRED='!f() { echo username=x-access-token; echo "password=$(cat '"$TOKEN_FILE"')"; }; f'
git -c credential.helper="$CRED" push origin HEAD:main
git -c credential.helper="$CRED" push origin "$TAG"

echo "[3/4] create release"
umask 077
TMP_HEADERS=$(mktemp)
printf 'Authorization: Bearer %s\nAccept: application/vnd.github+json\n' "$(tr -d '\r\n' < "$TOKEN_FILE")" > "$TMP_HEADERS"
trap 'rm -f "$TMP_HEADERS"' EXIT

BODY=$(python3 - "$VERSION" <<'PY'
import re, sys, pathlib
version = sys.argv[1]
text = pathlib.Path('CHANGELOG.md').read_text()
sections = re.split(r'^## ', text, flags=re.M)
for sec in sections[1:]:
    if sec.startswith(version):
        rest = sec[len(version):]
        rest = re.sub(r'^[\s—–-]*\d{4}-\d{2}-\d{2}\s*', '', rest)
        print(rest.strip())
        break
PY
)
PAYLOAD=$(python3 - "$TAG" "$VERSION" "$BODY" <<'PY'
import json, sys
tag, version, body = sys.argv[1], sys.argv[2], sys.argv[3]
print(json.dumps({"tag_name": tag, "name": f"UsagePlus {version}", "body": body,
                  "draft": False, "prerelease": False}, ensure_ascii=False))
PY
)
RELEASE=$(curl -s -X POST -H @"$TMP_HEADERS" "https://api.github.com/repos/$REPO/releases" -d "$PAYLOAD")
RELEASE_ID=$(printf '%s' "$RELEASE" | python3 -c 'import sys,json;print(json.load(sys.stdin).get("id",""))')
[ -n "$RELEASE_ID" ] || { printf '%s\n' "$RELEASE" >&2; exit 1; }

echo "[4/4] upload asset"
curl -s -X POST \
  -H @"$TMP_HEADERS" \
  -H "Content-Type: application/vnd.android.package-archive" \
  --data-binary @"$APK" \
  "https://uploads.github.com/repos/$REPO/releases/$RELEASE_ID/assets?name=$(basename "$APK")" \
  | python3 -c 'import sys,json;d=json.load(sys.stdin);print("asset:", d.get("name"), d.get("size"), d.get("browser_download_url"))'

echo "released $TAG -> https://github.com/$REPO/releases/tag/$TAG"
