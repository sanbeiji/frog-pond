#!/usr/bin/env python3
"""Portable host JVM unit-test stand-in fixture for LilyPondCompilerServiceTest on macOS/non-Linux hosts.

Note: Production Android APKs and connectedAndroidTest runs execute real upstream GNU LilyPond 2.24.4
(`jniLibs/<abi>/liblilypond.so` + `assets/lilypond-runtime.tar.gz`). Linux JVM unit tests execute the
static C++ fixture (`linux-{arm64,x86_64}/lilypond-standin`); macOS hosts with endpoint binary signing
policies execute this signed-interpreter stand-in so `./gradlew testDebugUnitTest` works everywhere.
"""
import os
import re
import struct
import sys

NOTE_RE = re.compile(r"\b([a-g](?:is|es)*[',]*\d*\.?)")
INCLUDE_RE = re.compile(r'\\include\s+"([^"]+)"')


def load_lines(path, out_lines, depth=0):
    if depth > 16 or not os.path.isfile(path):
        sys.stderr.write(f"{os.path.basename(path)}:1:1: error: cannot open file: `{path}'\n")
        return False
    base_dir = os.path.dirname(path) or "."
    base_name = os.path.basename(path)
    with open(path, "r", encoding="utf-8") as fh:
        for idx, raw in enumerate(fh, start=1):
            line = raw.rstrip("\r\n")
            m = INCLUDE_RE.search(line.split("%", 1)[0])
            if m:
                inc_path = os.path.join(base_dir, m.group(1))
                if not load_lines(inc_path, out_lines, depth + 1):
                    return False
            else:
                out_lines.append((base_name, idx, line))
    return True


def validate_and_extract_notes(lines):
    open_braces = []
    errors = []
    notes = []
    measure = 1
    in_block_comment = False

    for fname, lno, text in lines:
        i = 0
        n = len(text)
        clean_chars = []
        while i < n:
            if in_block_comment:
                end = text.find("%}", i)
                if end < 0:
                    i = n
                else:
                    in_block_comment = False
                    i = end + 2
                continue
            ch = text[i]
            if ch == "%":
                if i + 1 < n and text[i + 1] == "{":
                    in_block_comment = True
                    i += 2
                    continue
                break
            if ch == '"':
                i += 1
                while i < n:
                    if text[i] == "\\":
                        i += 2
                    elif text[i] == '"':
                        i += 1
                        break
                    else:
                        i += 1
                continue
            if ch == "{":
                open_braces.append((fname, lno, i + 1))
            elif ch == "}":
                if not open_braces:
                    errors.append(f"{fname}:{lno}:{i + 1}: error: unexpected '}}'\n")
                else:
                    open_braces.pop()
            clean_chars.append(ch)
            i += 1

        code_part = "".join(clean_chars)
        if not code_part.lstrip().startswith("\\"):
            for m in NOTE_RE.finditer(code_part):
                if len(notes) < 64:
                    notes.append((fname, lno, m.start() + 1, m.group(1), measure))
            measure += code_part.count("|")

    for fname, lno, col in open_braces:
        errors.append(f"{fname}:{lno}:{col}: error: unclosed '{{' — end of input\n")

    return errors, notes


def main():
    point_and_click = True
    output_prefix = ""
    input_path = ""
    args = sys.argv[1:]
    i = 0
    while i < len(args):
        arg = args[i]
        if arg in ("--version", "-v"):
            sys.stdout.write("GNU LilyPond 2.24.4 (FrogPond host test fixture)\n")
            return 0
        elif arg == "-dno-point-and-click":
            point_and_click = False
        elif arg == "-dpoint-and-click":
            point_and_click = True
        elif arg == "-o" and i + 1 < len(args):
            i += 1
            output_prefix = args[i]
        elif arg.startswith("--output="):
            output_prefix = arg[len("--output="):]
        elif arg and not arg.startswith("-"):
            input_path = arg
        i += 1

    if not input_path:
        sys.stderr.write("lilypond:1:1: error: no input .ly file specified\n")
        return 1

    if not output_prefix:
        output_prefix = os.path.splitext(input_path)[0]

    lines = []
    if not load_lines(input_path, lines):
        return 1

    errors, notes = validate_and_extract_notes(lines)
    if errors:
        sys.stderr.writelines(errors)
        return 1

    if not notes:
        notes.append((os.path.basename(input_path), 1, 1, "c4", 1))

    annot_objs = []
    if point_and_click:
        for idx, (fname, lno, col, _pitch, _m) in enumerate(notes):
            x1 = 72 + (idx % 12) * 36
            y1 = 700 - (idx // 12) * 40
            uri = f"textedit://{fname}:{lno}:{col}:{col}"
            annot_objs.append(
                f"<< /Type /Annot /Subtype /Link /Rect [ {x1} {y1} {x1 + 14} {y1 + 14} ] "
                f"/Border [ 0 0 0 ] /A << /Type /Action /S /URI /URI ({uri}) >> >>"
            )

    pdf_lines = [
        "%PDF-1.4",
        "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj",
        "2 0 obj << /Type /Pages /Kids [ 3 0 R ] /Count 1 >> endobj",
        "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [ 0 0 595 842 ] /Contents 4 0 R "
        + ("/Annots [ " + " ".join(f"{5 + k} 0 R" for k in range(len(annot_objs))) + " ] " if annot_objs else "")
        + ">> endobj",
        "4 0 obj << /Length 44 >> stream\n0.1 w 72 700 450 32 re S\nendstream endobj",
    ]
    for k, a in enumerate(annot_objs):
        pdf_lines.append(f"{5 + k} 0 obj {a} endobj")
    pdf_lines.append("trailer << /Root 1 0 R >>")
    pdf_lines.append("%%EOF")

    with open(f"{output_prefix}.pdf", "wb") as f_pdf:
        f_pdf.write(("\n".join(pdf_lines) + "\n").encode("latin1"))

    if point_and_click:
        with open(f"{output_prefix}.notes.tsv", "w", encoding="utf-8") as f_tsv:
            for idx, (fname, lno, col, pitch, meas) in enumerate(notes):
                nx = 0.12 + (idx % 12) * 0.06
                ny = 0.18 + (idx // 12) * 0.06
                f_tsv.write(f"{fname}\t{lno}\t{col}\t{pitch}\t{meas}\t{nx:.4f}\t{ny:.4f}\t0.0300\t0.0300\n")

    # Standard MIDI File (Format 1, 1 track, 480 ticks/quarter)
    trk = bytearray(b"\x00\xff\x51\x03\x07\xa1\x20\x00\x90\x3c\x50\x83\x60\x80\x3c\x00\x00\xff\x2f\x00")
    midi = bytearray()
    midi += b"MThd" + struct.pack(">IHHH", 6, 1, 1, 480)
    midi += b"MTrk" + struct.pack(">I", len(trk)) + trk
    with open(f"{output_prefix}.midi", "wb") as f_midi:
        f_midi.write(midi)

    return 0


if __name__ == "__main__":
    sys.exit(main())
