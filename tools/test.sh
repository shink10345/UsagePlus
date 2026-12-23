#!/usr/bin/env bash
# 纯逻辑 JVM 测试：计时状态机 + ProcInfo 深字段复用。
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -d "$OUT" \
  tests/stubs/android/app/ActivityManager.java \
  tests/stubs/org/json/JSONObject.java \
  app/src/main/java/com/dsh/usageplus/UsageTracker.java \
  app/src/main/java/com/dsh/usageplus/ErrorLog.java \
  app/src/main/java/com/dsh/usageplus/ProviderWait.java \
  app/src/main/java/com/dsh/usageplus/proc/ProcInfo.java \
  tests/TrackerTest.java
java -cp "$OUT" TrackerTest
