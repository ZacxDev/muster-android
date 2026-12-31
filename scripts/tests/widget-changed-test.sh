#!/usr/bin/env bash
# scripts/widget-changed: which changes start the emulator job.
set -euo pipefail
cd "$(dirname "$0")/../.."

check() { # <want> <path>...
  local want=$1 got
  shift
  got=$(printf '%s\n' "$@" | scripts/widget-changed)
  [ "$got" = "$want" ] || { echo "FAIL: $* -> $got, want $want" >&2; exit 1; }
}

check true feature/widget/src/main/res/values/strings.xml
check true README.md feature/stepup/src/main/AndroidManifest.xml
check true core/model/src/main/kotlin/x.kt
check true gradle/libs.versions.toml
check true .github/workflows/ci.yml
check false README.md docs/widget.md app/src/main/kotlin/x.kt feature/shell/src/x.kt
check false feature/widgets-other/x.kt
[ "$(scripts/widget-changed </dev/null)" = false ] || { echo "FAIL: no change at all" >&2; exit 1; }

# Every module the widget is built from is in the filter: a new one must be added to it.
grep -oE 'project\(":[a-z:]+"\)' feature/widget/build.gradle.kts | sed -E 's/.*":(.*)".*/\1/; s#:#/#g' | while read -r module; do
  check true "$module/src/x.kt"
done
echo "widget-changed: ok"
