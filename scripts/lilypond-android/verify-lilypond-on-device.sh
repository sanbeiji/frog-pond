#!/usr/bin/env bash
# Task 4 on-device verification: pushes `liblilypond.so` (into a separate `native-lib/` directory
# mimicking Android's `applicationInfo.nativeLibraryDir`) and `lilypond-runtime.tar.gz` (into a
# separate `runtime/` directory mimicking `filesDir/lilypond-runtime`) onto a connected Android
# device/emulator, then verifies:
#   1. `liblilypond.so --version` reports `GNU LilyPond 2.24.4 (running Guile 3.0)`.
#   2. All 6 FrogPond starter templates (`blank`, `solo-instrument` with beamed `fis8[ e]`,
#      `solo-plus-piano`, `piano-grand-staff`, `satb-choir`, `string-quintet`) compile with
#      `-dbackend=cairo -dpoint-and-click` to valid PDF + MIDI in < 3000 ms (< 3 s) each, with
#      zero Guile source-fallback or FontConfig errors and verified `textedit://` PDF links.
#   3. Compiling with `-dno-point-and-click` strips all `textedit://` URIs from the output PDF.
#
# Usage:
#   ./scripts/lilypond-android/verify-lilypond-on-device.sh [--device <serial>] [dist_dir]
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
BIN_PATH="$DIST/liblilypond.so"
TARBALL="$DIST/lilypond-runtime.tar.gz"
LOCAL_OUT="${LOCAL_OUT:-build/lilypond-device-verify}"

for req in "$BIN_PATH" "$TARBALL"; do
  if [[ ! -f "$req" ]]; then
    echo "Error: missing expected Task 4 artifact: $req" >&2
    exit 1
  fi
done

ADB=("$ADB_BIN")
if [[ -n "$DEVICE_SERIAL" ]]; then
  ADB+=("-s" "$DEVICE_SERIAL")
fi

STAGE_DIR="$(mktemp -d)"
trap 'rm -rf "$STAGE_DIR"' EXIT
mkdir -p "$STAGE_DIR/runtime" "$STAGE_DIR/scores" "$LOCAL_OUT"
tar -xzf "$TARBALL" -C "$STAGE_DIR/runtime"

LILY_VER="$(cd "$STAGE_DIR/runtime/share/lilypond" && ls -d [0-9]* | head -n 1)"
GUILE_EFF="$(cd "$STAGE_DIR/runtime/share/guile" && ls -d [0-9]*.[0-9]* | head -n 1)"
if [[ -z "$LILY_VER" || -z "$GUILE_EFF" ]]; then
  echo "Error: could not determine LilyPond/Guile versions inside $TARBALL" >&2
  exit 1
fi

# Stage all 6 FrogPond starter templates (matching ScoreModels.kt, with explicit beaming in solo-instrument).
cat > "$STAGE_DIR/scores/blank.ly" << 'EOF'
\version "2.24.0"

\header {
  title = "Untitled Score"
  composer = "FrogPond Composer"
}

\score {
  \relative c' {
    \clef treble
    \key c \major
    \time 4/4
    c4 d e f | g2 g | a4 a a a | g1 \bar "|."
  }
  \layout { }
  \midi { }
}
EOF

cat > "$STAGE_DIR/scores/solo-instrument.ly" << 'EOF'
\version "2.24.0"

\header {
  title = "Solo Etude in G Major"
  instrument = "Violin / Flute"
  composer = "FrogPond Composer"
}

melody = \relative c'' {
  \clef treble
  \key g \major
  \time 3/4
  \tempo "Allegretto" 4 = 112
  g4\mf b d | g2 fis8[ e] | d4 b g | a2 d,4 |
  g4 b d | e2 g4 | fis8[ e] d4 fis | g2. \bar "|."
}

\score {
  \new Staff \with { instrumentName = "Solo" } { \melody }
  \layout { }
  \midi { }
}
EOF

cat > "$STAGE_DIR/scores/solo-plus-piano.ly" << 'EOF'
\version "2.24.0"

\header {
  title = "Romanza for Solo & Piano"
  composer = "FrogPond Composer"
}

soloPart = \relative c'' {
  \clef treble
  \key d \minor
  \time 4/4
  \tempo "Andante espressivo" 4 = 76
  a2\mp f4 d | bes'2 a4 g | f4 e8 f g4 cis, | d1 \bar "|."
}

pianoUpper = \relative c' {
  \clef treble
  \key d \minor
  \time 4/4
  <d f a>2 <d f a> | <d g bes>2 <cis e a> | <d f a>2 <bes e g> | <a d f>1 \bar "|."
}

pianoLower = \relative c {
  \clef bass
  \key d \minor
  \time 4/4
  d2 c | bes2 a | d2 g,4 a | d,1 \bar "|."
}

\score {
  <<
    \new Staff \with { instrumentName = "Solo" } \soloPart
    \new PianoStaff \with { instrumentName = "Piano" } <<
      \new Staff = "upper" \pianoUpper
      \new Staff = "lower" \pianoLower
    >>
  >>
  \layout { }
  \midi { }
}
EOF

cat > "$STAGE_DIR/scores/piano-grand-staff.ly" << 'EOF'
\version "2.24.0"

\header {
  title = "Nocturne Sketch"
  composer = "FrogPond Composer"
}

upper = \relative c'' {
  \clef treble
  \key ees \major
  \time 6/8
  \tempo "Lento" 4. = 52
  bes4.\p( g'4 f8 | ees4 c8 bes4 aes8 | g4. f4 ees8 | f2.) \bar "|."
}

lower = \relative c {
  \clef bass
  \key ees \major
  \time 6/8
  ees,8 bes' g' ees, bes' g' | aes, ees' c' aes, ees' c' |
  ees,8 bes' g' g, bes' ees | bes, f' d' bes, f' d' \bar "|."
}

\score {
  \new PianoStaff \with { instrumentName = "Piano" } <<
    \new Staff = "upper" \upper
    \new Staff = "lower" \lower
  >>
  \layout { }
  \midi { }
}
EOF

cat > "$STAGE_DIR/scores/satb-choir.ly" << 'EOF'
\version "2.24.0"

\header {
  title = "Choral Counterpoint Exercise"
  composer = "FrogPond Composer"
}

soprano = \relative c'' {
  \key c \major \time 4/4
  c2 d | e2 c | f2 e | d1 | c1 \bar "|."
}
alto = \relative c' {
  \key c \major \time 4/4
  e2 g | g2 e | a2 g | g2( f) | e1 \bar "|."
}
tenor = \relative c' {
  \clef "treble_8" \key c \major \time 4/4
  g2 b | c2 g | c2 c | b1 | g1 \bar "|."
}
bass = \relative c {
  \clef bass \key c \major \time 4/4
  c2 g' | c,2 e | f2 c | g'1 | c,1 \bar "|."
}

\score {
  \new ChoirStaff <<
    \new Staff \with { instrumentName = "Soprano" } \soprano
    \new Staff \with { instrumentName = "Alto" } \alto
    \new Staff \with { instrumentName = "Tenor" } \tenor
    \new Staff \with { instrumentName = "Bass" } \bass
  >>
  \layout { }
  \midi { }
}
EOF

cat > "$STAGE_DIR/scores/string-quintet.ly" << 'EOF'
\version "2.24.0"

\header {
  title = "String Quintet in C Major"
  composer = "FrogPond Composer"
}

violinOne = \relative c'' {
  \clef treble \key c \major \time 4/4
  e4 g c b | a2 g | f4 d g f | e1 \bar "|."
}
violinTwo = \relative c'' {
  \clef treble \key c \major \time 4/4
  c4 e g g | f2 e | d4 b d d | c1 \bar "|."
}
viola = \relative c' {
  \clef alto \key c \major \time 4/4
  g4 c e d | c2 c | a4 f b g | g1 \bar "|."
}
cello = \relative c {
  \clef bass \key c \major \time 4/4
  c2 e | f2 c | d2 g, | c1 \bar "|."
}
contrabass = \relative c {
  \clef "bass_8" \key c \major \time 4/4
  c2 e | f2 c | d2 g, | c1 \bar "|."
}

\score {
  \new StaffGroup <<
    \new Staff \with { instrumentName = "Violin I" } \violinOne
    \new Staff \with { instrumentName = "Violin II" } \violinTwo
    \new Staff \with { instrumentName = "Viola" } \viola
    \new Staff \with { instrumentName = "Cello" } \cello
    \new Staff \with { instrumentName = "Double Bass" } \contrabass
  >>
  \layout { }
  \midi { }
}
EOF

REMOTE="/data/local/tmp/frogpond-lilypond"
echo "==> Pushing LilyPond ${LILY_VER} + Guile ${GUILE_EFF} runtime & liblilypond.so to ${DEVICE_SERIAL:-default-device}:$REMOTE..."
"${ADB[@]}" shell "rm -rf $REMOTE && mkdir -p $REMOTE/native-lib $REMOTE/runtime $REMOTE/scores $REMOTE/home $REMOTE/cache"
# Push `etc` and `share` BEFORE `lib` so `.go` files on device are strictly newer than `.scm` files!
for dir in etc share; do
  "${ADB[@]}" push "$STAGE_DIR/runtime/$dir" "$REMOTE/runtime/" >/dev/null
done
sleep 1
"${ADB[@]}" push "$STAGE_DIR/runtime/lib" "$REMOTE/runtime/" >/dev/null
"${ADB[@]}" push "$BIN_PATH" "$REMOTE/native-lib/liblilypond.so" >/dev/null
"${ADB[@]}" push "$STAGE_DIR/scores/." "$REMOTE/scores/" >/dev/null
"${ADB[@]}" shell "chmod 0755 $REMOTE/native-lib/liblilypond.so"

RT="$REMOTE/runtime"
LILY_ENV="HOME=$REMOTE/home XDG_CACHE_HOME=$REMOTE/cache LANG=C.UTF-8 LILYPOND_DATADIR=$RT/share/lilypond/$LILY_VER LILYPOND_LIBDIR=$RT/lib/lilypond/$LILY_VER GUILE_LOAD_PATH=$RT/share/guile/$GUILE_EFF GUILE_LOAD_COMPILED_PATH=$RT/lib/lilypond/$LILY_VER/ccache:$RT/lib/guile/$GUILE_EFF/ccache GUILE_AUTO_COMPILE=0 FONTCONFIG_FILE=$RT/etc/fonts/fonts.conf FONTCONFIG_PATH=$RT/etc/fonts"

FAILURES=0

echo
echo "--- 1. liblilypond.so --version"
VER_OUT="$("${ADB[@]}" shell "env $LILY_ENV $REMOTE/native-lib/liblilypond.so --version" 2>&1 | tr -d '\r')"
echo "$VER_OUT"
if grep -q "GNU LilyPond ${LILY_VER}" <<<"$VER_OUT" && grep -q "Guile ${GUILE_EFF}" <<<"$VER_OUT"; then
  echo "PASS: liblilypond.so --version"
else
  echo "FAIL: liblilypond.so --version"
  FAILURES=$((FAILURES + 1))
fi

echo
echo "--- 2. Cold FontConfig cache warm-up (initial compile populates \$LILYPOND_DATADIR/fontconfig)"
WARM_OUT="$("${ADB[@]}" shell "cd $REMOTE/scores && t0=\$(date +%s.%N); env $LILY_ENV $REMOTE/native-lib/liblilypond.so -dbackend=cairo -dpoint-and-click -o warmup blank.ly; rc=\$?; t1=\$(date +%s.%N); echo EXIT=\$rc T0=\$t0 T1=\$t1" 2>&1 | tr -d '\r')"
echo "$WARM_OUT"

TEMPLATES=(
  blank
  solo-instrument
  solo-plus-piano
  piano-grand-staff
  satb-choir
  string-quintet
)

compute_elapsed_ms() {
  python3 - "$1" "$2" "$3" << 'PYEOF'
import sys
t0_s, t1_s, host_ms = sys.argv[1], sys.argv[2], int(sys.argv[3])
try:
    ms = int(round((float(t1_s) - float(t0_s)) * 1000.0))
    print(ms if ms >= 0 else host_ms)
except Exception:
    print(host_ms)
PYEOF
}

check_pdf_and_midi_locally() {
  local pdf_file="$1"
  local midi_file="$2"
  local expect_links="$3"
  python3 - "$pdf_file" "$midi_file" "$expect_links" << 'PYEOF'
import re, sys, zlib

pdf_path, midi_path, expect_links = sys.argv[1], sys.argv[2], sys.argv[3] == "yes"
pdf = open(pdf_path, "rb").read()
midi = open(midi_path, "rb").read()

if not pdf.startswith(b"%PDF-1."):
    sys.stderr.write(f"Invalid PDF header in {pdf_path}\n")
    sys.exit(1)
if not midi.startswith(b"MThd") or len(midi) < 32:
    sys.stderr.write(f"Invalid MIDI file {midi_path} (len={len(midi)})\n")
    sys.exit(1)

# Search both raw PDF bytes and FlateDecode streams (Cairo 1.18 PDF 1.7 /ObjStm) for textedit:// links.
corpus = [pdf]
for m in re.finditer(rb"stream\r?\n(.*?)\r?\nendstream", pdf, re.DOTALL):
    try:
        corpus.append(zlib.decompress(m.group(1)))
    except Exception:
        pass
joined = b"\n".join(corpus)
links = re.findall(rb"textedit://[^\s)>]+", joined)

if expect_links and len(links) == 0:
    sys.stderr.write(f"Expected textedit:// Point-and-Click links in {pdf_path}, found 0\n")
    sys.exit(1)
if not expect_links and len(links) != 0:
    sys.stderr.write(f"Expected 0 textedit:// links with -dno-point-and-click in {pdf_path}, found {len(links)}\n")
    sys.exit(1)

print(f"  Verified local artifacts: pdf={len(pdf)}B, midi={len(midi)}B, textedit_links={len(links)}")
PYEOF
}

echo
echo "--- 3. Benchmarking all 6 starter templates (-dbackend=cairo -dpoint-and-click, target < 3000 ms)"
for slug in "${TEMPLATES[@]}"; do
  echo
  echo ">>> Compiling ${slug}.ly..."
  HOST_T0_MS="$(python3 -c 'import time; print(int(time.time() * 1000))')"
  OUT="$("${ADB[@]}" shell "cd $REMOTE/scores && rm -f ${slug}.pdf ${slug}.midi && t0=\$(date +%s.%N); env $LILY_ENV $REMOTE/native-lib/liblilypond.so -dbackend=cairo -dpoint-and-click -o ${slug} ${slug}.ly; rc=\$?; t1=\$(date +%s.%N); echo __RESULT__ EXIT=\$rc T0=\$t0 T1=\$t1" 2>&1 | tr -d '\r')"
  HOST_T1_MS="$(python3 -c 'import time; print(int(time.time() * 1000))')"
  HOST_ELAPSED_MS=$(( HOST_T1_MS - HOST_T0_MS ))
  echo "$OUT"

  RES_LINE="$(grep '__RESULT__' <<<"$OUT" | tail -n 1 || true)"
  EXIT_CODE="$(sed -n 's/.*EXIT=\([0-9-]*\).*/\1/p' <<<"$RES_LINE")"
  DEV_T0="$(sed -n 's/.*T0=\([^ ]*\).*/\1/p' <<<"$RES_LINE")"
  DEV_T1="$(sed -n 's/.*T1=\([^ ]*\).*/\1/p' <<<"$RES_LINE")"
  ELAPSED_MS="$(compute_elapsed_ms "$DEV_T0" "$DEV_T1" "$HOST_ELAPSED_MS")"

  if grep -Eq 'is newer than compiled|auto-compilation is enabled|Fontconfig error' <<<"$OUT"; then
    echo "FAIL: ${slug} emitted unexpected Guile bytecode-staleness or Fontconfig error"
    FAILURES=$((FAILURES + 1))
    continue
  fi

  if [[ "$EXIT_CODE" != "0" || -z "$ELAPSED_MS" ]]; then
    echo "FAIL: ${slug} exited with $EXIT_CODE"
    FAILURES=$((FAILURES + 1))
    continue
  fi

  "${ADB[@]}" pull "$REMOTE/scores/${slug}.pdf" "$LOCAL_OUT/${slug}.pdf" >/dev/null
  "${ADB[@]}" pull "$REMOTE/scores/${slug}.midi" "$LOCAL_OUT/${slug}.midi" >/dev/null

  if ! check_pdf_and_midi_locally "$LOCAL_OUT/${slug}.pdf" "$LOCAL_OUT/${slug}.midi" "yes"; then
    echo "FAIL: ${slug} PDF/MIDI validation failed"
    FAILURES=$((FAILURES + 1))
    continue
  fi

  if (( ELAPSED_MS >= 3000 )); then
    echo "FAIL: ${slug} took ${ELAPSED_MS} ms (exceeds 3000 ms target)"
    FAILURES=$((FAILURES + 1))
  else
    echo "PASS: ${slug} compiled in ${ELAPSED_MS} ms (< 3000 ms)"
  fi
done

echo
echo "--- 4. Verifying -dno-point-and-click export hygiene (solo-instrument-export)"
EXPORT_OUT="$("${ADB[@]}" shell "cd $REMOTE/scores && env $LILY_ENV $REMOTE/native-lib/liblilypond.so -dbackend=cairo -dno-point-and-click -o solo-export solo-instrument.ly" 2>&1 | tr -d '\r')"
echo "$EXPORT_OUT"
"${ADB[@]}" pull "$REMOTE/scores/solo-export.pdf" "$LOCAL_OUT/solo-export.pdf" >/dev/null
"${ADB[@]}" pull "$REMOTE/scores/solo-export.midi" "$LOCAL_OUT/solo-export.midi" >/dev/null
if check_pdf_and_midi_locally "$LOCAL_OUT/solo-export.pdf" "$LOCAL_OUT/solo-export.midi" "no"; then
  echo "PASS: -dno-point-and-click stripped all textedit:// links"
else
  echo "FAIL: -dno-point-and-click check failed"
  FAILURES=$((FAILURES + 1))
fi

echo
if [[ "$FAILURES" -eq 0 ]]; then
  echo "==> All Task 4 LilyPond 2.24.4 on-device checks & < 3 s benchmarks PASSED on ${DEVICE_SERIAL:-default-device}."
  echo "    Pulled PDFs & MIDIs saved in: $LOCAL_OUT"
else
  echo "==> $FAILURES Task 4 LilyPond check(s) FAILED on ${DEVICE_SERIAL:-default-device}." >&2
  exit 1
fi
