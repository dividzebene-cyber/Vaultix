#!/usr/bin/env sh
set -e
GRADLE_VERSION="8.7"
GRADLE_HOME="$HOME/.gradle/wrapper/dists/gradle-${GRADLE_VERSION}-bin/manual"
mkdir -p "$GRADLE_HOME"
ZIP_FILE="$GRADLE_HOME/gradle.zip"
if [ ! -x "$GRADLE_HOME/gradle-${GRADLE_VERSION}/bin/gradle" ]; then
  curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$ZIP_FILE"
  unzip -qo "$ZIP_FILE" -d "$GRADLE_HOME"
  rm -f "$ZIP_FILE"
fi
exec "$GRADLE_HOME/gradle-${GRADLE_VERSION}/bin/gradle" "$@"
