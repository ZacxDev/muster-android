#!/usr/bin/env bash
# scripts/widget-screens against a made-up adb that drops off in the middle of a
# copy: every picture arrives whole in the end, or the script fails.
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/bin" "$tmp/phone/files/widget/dark"
for i in $(seq 1 95); do head -c 3000 /dev/urandom >"$tmp/phone/files/widget/dark/state--$i.png"; done

cat >"$tmp/bin/adb" <<'ADB'
#!/usr/bin/env bash
case "$1 ${2:-}" in
  "get-serialno ") echo emulator-5554 ;;
  "shell getprop") echo 35 ;;
  "shell am") echo "$FAKE_TESTS" ;;
  "shell run-as") shift 3; cd "$FAKE_PHONE" && "$@" ;;
  "exec-out run-as")
    shift 3
    n=$(($(cat "$FAKE_COUNT" 2>/dev/null || echo 0) + 1))
    echo "$n" >"$FAKE_COUNT"
    cd "$FAKE_PHONE"
    # A dropped copy: its beginning, and an error.
    if [ "$n" -le "$FAKE_DROPS" ]; then "$@" | head -c 50000; exit 1; fi
    "$@" ;;
esac
ADB
chmod +x "$tmp/bin/adb"

run() { # <drops> <what the tests said>
  rm -rf "$tmp/out" "$tmp/count"
  PATH="$tmp/bin:$PATH" FAKE_PHONE="$tmp/phone" FAKE_COUNT="$tmp/count" FAKE_DROPS=$1 FAKE_TESTS=$2 WIDGET_SCREENS_PAUSE=0 \
    scripts/widget-screens none.apk "$tmp/out" dark >"$tmp/log" 2>&1
}
fail() { echo "FAIL: $1"; cat "$tmp/log"; exit 1; }

run 0 "OK (4 tests)" || fail "a good run is green"
diff -r "$tmp/phone/files/widget/dark" "$tmp/out/dark" || fail "every picture, as it was"
run 2 "OK (4 tests)" || fail "two drops are got over"
diff -r "$tmp/phone/files/widget/dark" "$tmp/out/dark" || fail "no picture is left cut short by a drop"
if run 99 "OK (4 tests)"; then fail "pictures that never came are a failure"; fi
[ "$(cat "$tmp/count")" -le 5 ] || fail "it gives up after five tries"
if run 0 "FAILURES!!!"; then fail "a red test is a failure, whatever was copied"; fi
echo "widget-screens: ok"
