#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z ${JAVA_HOME:-} && -f .local/env.sh ]]; then source .local/env.sh; fi
mkdir -p build
mkdir -p build/native
swiftc -O scripts/Recognize.swift -o build/native/FolioVision
dir="$(mktemp -d "$PWD/build/pdfkit.XXXXXX")"
export FOLIO_TEST_EXPORT="$dir/annotated.pdf"
./gradlew :app-desktop:test --tests 'studio.folio.desktop.SourcesTest' --rerun-tasks
swift scripts/InspectPDF.swift "$FOLIO_TEST_EXPORT"
