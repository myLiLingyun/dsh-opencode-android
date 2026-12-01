#!/usr/bin/env bash
# One-shot build: offline runtime image + debug APK.
set -euo pipefail
cd "$(dirname "$0")/.."

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}"

# Always clean: incremental packaging of the huge runtime asset can leave stale
# bytes behind and inflate the APK.
if [ -x ./gradlew ]; then
  GRADLE_CMD=./gradlew
elif command -v gradle >/dev/null 2>&1; then
  GRADLE_CMD=gradle
else
  echo "找不到 gradle：请安装 Gradle 9.x，或设置 GRADLE 环境变量指向 gradle 可执行文件" >&2
  exit 1
fi
GRADLE_CMD="${GRADLE:-$GRADLE_CMD}"

# The APK contains no runtime and no native libraries; build it standalone.
"$GRADLE_CMD" clean :app:assembleDebug

echo "APK: app/build/outputs/apk/debug/app-debug.apk"
