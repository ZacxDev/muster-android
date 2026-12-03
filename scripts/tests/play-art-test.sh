#!/usr/bin/env bash
# Tests scripts/render-play-art --check: it accepts the committed Play
# graphics and refuses each way they can be wrong for Play. Needs no
# renderer; works on a copy in a temp dir, deleted at exit.
#   scripts/tests/play-art-test.sh
set -euo pipefail
root=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

pass=0 fail=0
check() { # name, want-exit, got-exit, [message the log must contain]
    if [[ "$2" == "$3" ]] && { [[ -z "${4:-}" ]] || grep -qF -- "$4" "$tmp/log"; }; then
        echo "ok   $1"; pass=$((pass + 1))
    else
        echo "FAIL $1: exit $3, want $2${4:+, and \"$4\"}"; sed 's/^/     | /' "$tmp/log"; fail=$((fail + 1))
    fi
}
# fresh: a copy of what --check reads, in $tmp/r.
fresh() {
    rm -rf "$tmp/r"; mkdir -p "$tmp/r/scripts" "$tmp/r/docs"
    cp "$root/scripts/render-play-art" "$tmp/r/scripts/"
    cp -r "$root/docs/brand" "$root/docs/play" "$tmp/r/docs/"
}
run() { set +e; "$tmp/r/scripts/render-play-art" --check >"$tmp/log" 2>&1; rc=$?; set -e; }
icon=docs/play/icon-512.png
feature=docs/play/feature-graphic-1024x500.png

fresh; run
check "accepts the committed graphics" 0 "$rc" "render-play-art: ok"

fresh; cp "$tmp/r/$icon" "$tmp/r/$feature"; run
check "refuses an RGBA, square feature graphic" 1 "$rc" "feature graphic: 512x512, want 1024x500"
grep -qF "feature graphic: PNG colour type 6, want 2" "$tmp/log" && check "names the alpha channel" 0 0 || check "names the alpha channel" 0 1

fresh; cp "$tmp/r/$feature" "$tmp/r/$icon"; run
check "refuses an RGB icon" 1 "$rc" "app icon: PNG colour type 2, want 6"

# An RGB file can still carry transparency, in a tRNS chunk after IHDR.
fresh
{ head -c 33 "$root/$feature"; printf '\000\000\000\006tRNS\000\021\000\017\000\034\000\000\000\000'; tail -c +34 "$root/$feature"; } >"$tmp/r/$feature"
run
check "refuses a feature graphic with a tRNS chunk" 1 "$rc" "feature graphic: has a tRNS (transparency) chunk"

fresh; head -c 200 "$root/$feature" >"$tmp/r/$feature"; run
check "refuses a truncated PNG" 1 "$rc" "feature graphic: no IEND chunk"

fresh; printf 'not a png' >"$tmp/r/$icon"; run
check "refuses a file that is not a PNG" 1 "$rc" "app icon: $tmp/r/$icon is not a PNG"

fresh; sed -i 's/#E4B556/#E4B557/' "$tmp/r/docs/brand/icon-maskable.svg"; run
check "refuses an edited copy of the pack's icon" 1 "$rc" "icon-maskable.svg is not the pack's copy"

fresh; sed -i 's/#EEEBF7/#EEEBF8/' "$tmp/r/docs/brand/lockup-horizontal.svg"; run
check "refuses an edited copy of the pack's lockup" 1 "$rc" "lockup-horizontal.svg is not the pack's copy"

echo "$pass passed, $fail failed"
((fail == 0))
