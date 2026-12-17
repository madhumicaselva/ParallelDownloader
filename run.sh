#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

if ! command -v java >/dev/null 2>&1; then
  echo "[ERROR] Java 17 or newer was not found on PATH."
  echo "Install JDK 17+ (e.g., https://adoptium.net) and try again."
  exit 1
fi

JAVA_VER="$(java -version 2>&1 | awk -F '"' '/version/ {print $2}')"
MAJOR_VER="$(echo "$JAVA_VER" | awk -F '[.-]' '{if ($1 == 1) print $2; else print $1}')"
if [ -n "${MAJOR_VER:-}" ] && [ "$MAJOR_VER" -lt 17 ]; then
  echo "[ERROR] Detected Java $JAVA_VER, but Mini IDM requires JDK 17 or newer."
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ]; then
  DETECTED_HOME="$(java -XshowSettings:properties -version 2>&1 | awk -F '= ' '/java\.home =/ {print $2; exit}')"
  if [ -n "${DETECTED_HOME:-}" ]; then
    export JAVA_HOME="$DETECTED_HOME"
  fi
fi

if [ -f "target/mini-idm-1.0.0.jar" ]; then
  echo "Launching packaged Mini IDM..."
  exec java -jar "target/mini-idm-1.0.0.jar"
fi

chmod +x ./mvnw
echo "Building and launching Mini IDM via Maven Wrapper..."
exec ./mvnw javafx:run
