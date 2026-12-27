#!/usr/bin/env bash
set -euo pipefail

target=${1:-all}
if [ "$#" -gt 1 ]; then
    printf 'Usage: %s [app|desktop|all]\n' "$0" >&2
    exit 2
fi
cd -- "$(dirname -- "$0")/.."

desktop_smoke() {
    exec desktop/gradlew -p desktop test --console=plain \
        --tests '*StoresTest' --tests '*PdfTest' --tests '*WeatherTest' --tests '*WhatsNewTest'
}

case "$target" in
    app) exec ./gradlew :app:testDebugUnitTest --console=plain ;;
    desktop) desktop_smoke ;;
    all)
        ./gradlew :app:testDebugUnitTest --console=plain
        desktop_smoke
        ;;
    *) printf 'Usage: %s [app|desktop|all]\n' "$0" >&2; exit 2 ;;
esac
