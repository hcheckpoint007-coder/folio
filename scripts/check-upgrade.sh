#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to a full JDK 21}"
prior=${1:-dist/Folio.app}
current=${2:-dist/Folio-2/Folio.app}
mkdir -p .local
dir=$(mktemp -d "$PWD/.local/upgrade.XXXXXX")
for app in "$prior" "$current"; do test -d "$app/Contents/app"; done
"$JAVA_HOME/bin/java" -cp "$prior/Contents/app/*" scripts/CheckUpgrade.java "$dir" create
"$JAVA_HOME/bin/java" -cp "$current/Contents/app/*" scripts/CheckUpgrade.java "$dir" verify
