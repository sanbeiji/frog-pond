#!/usr/bin/env bash
# Task 3 on-device verification: pushes the Guile runtime (guile-runtime-<abi>.tar.gz) and the
# libguile embedding smoke test to a connected Android device/emulator, then checks that Guile:
#   1. starts and reports its version,
#   2. evaluates (+ 1 2) => 3,
#   3. loads precompiled modules (ice-9 regex, srfi-1, srfi-13, ...) with GUILE_AUTO_COMPILE=0,
#   4. boots and loads modules with NO .scm sources on the load path (pure .go bytecode),
#   5. works when embedded in a C program linked against libguile-3.0.a via pkg-config.
#
# Usage:
#   ./scripts/lilypond-android/verify-guile-on-device.sh [--device <serial>] [dist_dir]
set -euo pipefail

ADB_BIN="${ADB_BIN:-adb}"
DEVICE_SERIAL="${ANDROID_SERIAL:-}"

if [[ "${1:-}" == "--device" || "${1:-}" == "-s" ]]; then
  if [[ $# -lt 2 ]]; then
    echo "Error: --device requires a serial argument (e.g. emulator-5554)" >&2
    exit 1
  fi
  DEVICE_SERIAL="$2"
  shift 2
fi

DIST="${1:-build/lilypond-android/dist/arm64-v8a}"

shopt -s nullglob
TARBALLS=("$DIST"/guile-runtime-*.tar.gz)
shopt -u nullglob
if [[ ${#TARBALLS[@]} -eq 0 ]]; then
  echo "Error: no guile-runtime-*.tar.gz found in $DIST" >&2
  exit 1
fi
TARBALL="${TARBALLS[0]}"
EMBED_BIN="$DIST/guile-embed-smoke-test"

ADB=("$ADB_BIN")
if [[ -n "$DEVICE_SERIAL" ]]; then
  ADB+=("-s" "$DEVICE_SERIAL")
fi

STAGE_DIR="$(mktemp -d)"
trap 'rm -rf "$STAGE_DIR"' EXIT
tar -xzf "$TARBALL" -C "$STAGE_DIR"

EFFECTIVE="$(cd "$STAGE_DIR/share/guile" && ls -d [0-9]*.[0-9]* | head -n 1)"
if [[ -z "$EFFECTIVE" ]]; then
  echo "Error: could not determine Guile effective version from $TARBALL" >&2
  exit 1
fi

cat > "$STAGE_DIR/frogpond-guile-smoke.scm" << 'EOF'
;;; FrogPond Task 3 on-device Guile smoke test (runs with GUILE_AUTO_COMPILE=0).
(use-modules (ice-9 regex)
             (ice-9 format)
             (ice-9 rdelim)
             (ice-9 optargs)
             (srfi srfi-1)
             (srfi srfi-13)
             (system vm program))

;; File recorded in the debug info of a compiled procedure (proves it came from a .go file).
(define (compiled-source-file proc)
  (let ((sources (program-sources proc)))
    (if (and (pair? sources) (pair? (car sources)) (pair? (cdar sources)))
        (cadar sources)
        "unknown")))

(define m (string-match "[0-9]+" "FrogPond2024"))
(define regex-result (and m (match:substring m)))
(define fold-result (fold + 0 (iota 10 1)))
(define upcased (string-upcase "lilypond"))
(define sources-on-load-path?
  (any (lambda (dir) (string-contains dir "frogpond-guile/share")) %load-path))

(define ok?
  (and (equal? regex-result "2024")
       (= (+ 1 2) 3)
       (= fold-result 55)
       (equal? upcased "LILYPOND")))

(format #t "FrogPond Guile Smoke ~a | version=~a | (+ 1 2)=~a | regex=~a | srfi-1 fold=~a | srfi-13=~a | match:substring compiled from ~a | scm-sources-on-load-path=~a~%"
        (if ok? "OK" "FAILED")
        (version) (+ 1 2) regex-result fold-result upcased
        (compiled-source-file match:substring)
        (if sources-on-load-path? "yes" "no (pure .go)"))
(exit (if ok? 0 1))
EOF

REMOTE=/data/local/tmp/frogpond-guile
echo "==> Pushing Guile ${EFFECTIVE} runtime ($(basename "$TARBALL")) to ${DEVICE_SERIAL:-default-device}:$REMOTE..."
"${ADB[@]}" shell "rm -rf $REMOTE && mkdir -p $REMOTE/home $REMOTE/cache"
for dir in bin share lib; do
  "${ADB[@]}" push "$STAGE_DIR/$dir" "$REMOTE/"
done
"${ADB[@]}" push "$STAGE_DIR/frogpond-guile-smoke.scm" "$REMOTE/"
if [[ -f "$EMBED_BIN" ]]; then
  "${ADB[@]}" push "$EMBED_BIN" "$REMOTE/"
fi
"${ADB[@]}" shell "chmod 0755 $REMOTE/bin/guile; if [ -f $REMOTE/guile-embed-smoke-test ]; then chmod 0755 $REMOTE/guile-embed-smoke-test; fi"

BASE_ENV="HOME=$REMOTE/home XDG_CACHE_HOME=$REMOTE/cache LANG=C.UTF-8 GUILE_AUTO_COMPILE=0 GUILE_LOAD_COMPILED_PATH=$REMOTE/lib/guile/$EFFECTIVE/ccache"
FULL_ENV="$BASE_ENV GUILE_LOAD_PATH=$REMOTE/share/guile/$EFFECTIVE"

FAILURES=0

run_check() {
  local label="$1"
  local expect="$2"
  local command="$3"
  local output status
  echo
  echo "--- $label"
  set +e
  output="$("${ADB[@]}" shell "cd $REMOTE && $command" 2>&1 | tr -d '\r')"
  status=$?
  set -e
  echo "$output"
  if [[ $status -eq 0 ]] && grep -q -- "$expect" <<<"$output"; then
    echo "PASS: $label"
  else
    echo "FAIL: $label (exit=$status, expected output containing: $expect)"
    FAILURES=$((FAILURES + 1))
  fi
}

run_check "guile --version" \
  "GNU Guile" \
  "env $FULL_ENV ./bin/guile --version"

run_check "guile -c '(display (+ 1 2))'" \
  "^3$" \
  "env $FULL_ENV ./bin/guile -c '(display (+ 1 2)) (newline)'"

run_check "Precompiled modules with .scm sources available" \
  "FrogPond Guile Smoke OK" \
  "env $FULL_ENV ./bin/guile -s frogpond-guile-smoke.scm"

run_check "Pure .go bytecode boot (no .scm on load path)" \
  "scm-sources-on-load-path=no (pure .go)" \
  "env $BASE_ENV ./bin/guile -s frogpond-guile-smoke.scm"

if [[ -f "$EMBED_BIN" ]]; then
  run_check "libguile embedding (scm_with_guile + scm_c_eval_string)" \
    "Guile embed smoke OK" \
    "env $FULL_ENV ./guile-embed-smoke-test"
fi

echo
echo "--- Cold-start timing: guile -c '(exit 0)' (pure .go)"
"${ADB[@]}" shell "cd $REMOTE && time env $BASE_ENV ./bin/guile -c '(exit 0)'" 2>&1 | tr -d '\r' || true

echo
if [[ $FAILURES -eq 0 ]]; then
  echo "==> All Guile on-device checks passed on ${DEVICE_SERIAL:-default-device}."
else
  echo "==> $FAILURES Guile on-device check(s) FAILED on ${DEVICE_SERIAL:-default-device}." >&2
  exit 1
fi
