#!/usr/bin/env bash
# Bump the module version in build.sh + AndroidManifest.xml + Protocol.java.
# Usage: tools/bump-version.sh 1.2.0 [versionCode]
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${1:?usage: tools/bump-version.sh <versionName> [versionCode]}"
CODE="${2:-}"

if [ -z "$CODE" ]; then
  CODE=$(grep -m1 'android:versionCode="' app/src/main/AndroidManifest.xml \
    | sed 's/.*android:versionCode="\([0-9]*\)".*/\1/')
  CODE=$((CODE + 1))
fi

python3 - "$VERSION" "$CODE" <<'PY'
import pathlib, re, sys
version, code = sys.argv[1], sys.argv[2]

p = pathlib.Path('app/src/main/AndroidManifest.xml')
s = p.read_text()
s = re.sub(r'android:versionCode="\d+"', f'android:versionCode="{code}"', s)
s = re.sub(r'android:versionName="[^"]+"', f'android:versionName="{version}"', s)
p.write_text(s)

p = pathlib.Path('build.sh')
s = p.read_text()
s = re.sub(r'^VERSION_NAME=.*$', f'VERSION_NAME={version}', s, flags=re.M)
s = re.sub(r'^VERSION_CODE=.*$', f'VERSION_CODE={code}', s, flags=re.M)
p.write_text(s)

p = pathlib.Path('app/src/main/java/com/dsh/usageplus/Protocol.java')
s = p.read_text()
s = re.sub(r'VERSION_NAME = "[^"]+"', f'VERSION_NAME = "{version}"', s)
p.write_text(s)
PY

echo "version -> $VERSION ($CODE)"
echo "remember to update CHANGELOG.md before releasing"
