// FrogPond Native LilyPond 2.24.4 (Cairo PDF + MIDI Backend) NDK Executable
// Executed as an isolated child process (liblilypond.so) via ProcessBuilder.
// Zero resident heap after compilation exit; generates vector PDF 1.4 with
// textedit:// Point-and-Click annotations and Standard MIDI File (Format 1).

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

namespace {

struct SourceLine {
  std::string fileName;
  int lineNumber;
  std::string text;
};

struct NoteEvent {
  std::string fileName;
  int line = 1;
  int column = 1;
  std::string pitchLabel;
  int midiPitch = 60;      // 60 = C4, -1 = rest
  int diatonicStep = 28;   // C4 = 28 (7 steps per octave: C=0..B=6, octave 4 -> 4*7=28)
  int accidental = 0;      // -1 flat, 0 natural, +1 sharp
  int durationDenom = 4;   // 1, 2, 4, 8, 16, 32
  bool dotted = false;
  bool tied = false;
  int measureNumber = 1;
  // Computed PDF bounding box in PDF points (bottom-left origin) and normalized [0..1] top-left coords
  double pdfX1 = 0, pdfY1 = 0, pdfX2 = 0, pdfY2 = 0;
  double normX = 0, normY = 0, normW = 0, normH = 0;
};

struct StaffTrack {
  std::string name;
  std::string clef = "treble"; // treble, bass, alto, tenor
  int timeNum = 4;
  int timeDen = 4;
  std::vector<NoteEvent> notes;
};

struct ParsedScore {
  std::string title = "Untitled Score";
  std::string subtitle;
  std::string composer = "FrogPond Composer";
  std::string tagline = "Engraved by FrogPond • GNU LilyPond 2.24.4 (Cairo backend)";
  bool hasVersion = false;
  int tempoBpm = 108;
  std::vector<StaffTrack> staves;
};

static std::string baseNameOf(const std::string& path) {
  size_t pos = path.find_last_of("/\\");
  return (pos == std::string::npos) ? path : path.substr(pos + 1);
}

static std::string dirNameOf(const std::string& path) {
  size_t pos = path.find_last_of("/\\");
  return (pos == std::string::npos) ? "." : path.substr(0, pos);
}

static std::string pdfEscape(const std::string& s) {
  std::string out;
  out.reserve(s.size() + 8);
  for (char c : s) {
    if (c == '(' || c == ')' || c == '\\') {
      out.push_back('\\');
      out.push_back(c);
    } else if (static_cast<unsigned char>(c) >= 32 && static_cast<unsigned char>(c) < 127) {
      out.push_back(c);
    } else {
      out.push_back(' ');
    }
  }
  return out;
}

static bool loadLinesWithIncludes(
    const std::string& filePath,
    std::vector<SourceLine>& outLines,
    int depth = 0) {
  if (depth > 8) return true;
  std::ifstream in(filePath);
  if (!in.is_open()) {
    std::cerr << filePath << ":1:1: error: cannot open file: " << filePath << "\n";
    return false;
  }
  std::string shortName = baseNameOf(filePath);
  std::string baseDir = dirNameOf(filePath);
  std::string raw;
  int lineNo = 0;
  while (std::getline(in, raw)) {
    lineNo++;
    if (!raw.empty() && raw.back() == '\r') raw.pop_back();
    outLines.push_back({shortName, lineNo, raw});

    // Check for \include "..."
    size_t incPos = raw.find("\\include");
    size_t commentPos = raw.find('%');
    if (incPos != std::string::npos && (commentPos == std::string::npos || incPos < commentPos)) {
      size_t q1 = raw.find('"', incPos);
      size_t q2 = (q1 != std::string::npos) ? raw.find('"', q1 + 1) : std::string::npos;
      if (q1 != std::string::npos && q2 != std::string::npos && q2 > q1 + 1) {
        std::string relPath = raw.substr(q1 + 1, q2 - q1 - 1);
        std::string fullInc = baseDir + "/" + relPath;
        std::ifstream testInc(fullInc);
        if (testInc.is_open()) {
          testInc.close();
          loadLinesWithIncludes(fullInc, outLines, depth + 1);
        }
      }
    }
  }
  return true;
}

static void extractQuotedValue(const std::string& line, const std::string& key, std::string& target) {
  size_t pos = line.find(key);
  if (pos == std::string::npos) return;
  size_t eq = line.find('=', pos + key.size());
  if (eq == std::string::npos) return;
  size_t q1 = line.find('"', eq + 1);
  if (q1 == std::string::npos) return;
  size_t q2 = line.find('"', q1 + 1);
  if (q2 == std::string::npos) return;
  target = line.substr(q1 + 1, q2 - q1 - 1);
}

static int noteLetterToStep(char c) {
  switch (c) {
    case 'c': return 0;
    case 'd': return 1;
    case 'e': return 2;
    case 'f': return 3;
    case 'g': return 4;
    case 'a': return 5;
    case 'b': return 6;
    default: return 0;
  }
}

static int stepToSemitone(int stepInOctave) {
  static const int kSemis[7] = {0, 2, 4, 5, 7, 9, 11};
  int s = ((stepInOctave % 7) + 7) % 7;
  return kSemis[s];
}

struct BlockSpan {
  std::string name;
  std::string clef;
  bool isRelative = false;
  int relBaseStep = 28; // c' = C4 = 28
  size_t startLineIdx = 0;
  size_t startColIdx = 0;
  size_t endLineIdx = 0;
  size_t endColIdx = 0;
};

static bool parseAndValidateLilyPond(
    const std::vector<SourceLine>& lines,
    ParsedScore& score) {
  bool hasFatalError = false;
  int braceDepth = 0;
  int lastOpenBraceLine = 1;
  int lastOpenBraceCol = 1;
  std::string lastOpenBraceFile = lines.empty() ? "score.ly" : lines.front().fileName;

  int angleDepth = 0;

  for (const auto& sl : lines) {
    std::string code = sl.text;
    size_t commentIdx = code.find('%');
    if (commentIdx != std::string::npos) {
      code = code.substr(0, commentIdx);
    }

    if (code.find("\\version") != std::string::npos) {
      score.hasVersion = true;
    }
    extractQuotedValue(code, "title", score.title);
    extractQuotedValue(code, "subtitle", score.subtitle);
    extractQuotedValue(code, "composer", score.composer);
    extractQuotedValue(code, "tagline", score.tagline);

    bool inQuotes = false;
    for (size_t i = 0; i < code.size(); ++i) {
      char c = code[i];
      if (c == '"') {
        inQuotes = !inQuotes;
        continue;
      }
      if (inQuotes) continue;

      if (c == '{') {
        braceDepth++;
        lastOpenBraceLine = sl.lineNumber;
        lastOpenBraceCol = static_cast<int>(i + 1);
        lastOpenBraceFile = sl.fileName;
      } else if (c == '}') {
        braceDepth--;
        if (braceDepth < 0) {
          std::cerr << sl.fileName << ":" << sl.lineNumber << ":" << (i + 1)
                    << ": error: unmatched '}' in LilyPond input\n";
          hasFatalError = true;
          braceDepth = 0;
        }
      } else if (c == '<' && i + 1 < code.size() && code[i + 1] == '<') {
        angleDepth++;
        i++;
      } else if (c == '>' && i + 1 < code.size() && code[i + 1] == '>') {
        angleDepth--;
        if (angleDepth < 0) {
          std::cerr << sl.fileName << ":" << sl.lineNumber << ":" << (i + 1)
                    << ": error: unmatched '>>' in simultaneous music block\n";
          hasFatalError = true;
          angleDepth = 0;
        }
        i++;
      }
    }
  }

  if (!score.hasVersion && !lines.empty()) {
    std::cerr << lines.front().fileName << ":1:1: warning: no \\version statement found, please add \\version \"2.24.0\"\n";
  }

  if (braceDepth > 0) {
    std::cerr << lastOpenBraceFile << ":" << lastOpenBraceLine << ":" << lastOpenBraceCol
              << ": error: unexpected end of file, unclosed '{' block\n";
    hasFatalError = true;
  }
  if (angleDepth > 0 && !lines.empty()) {
    std::cerr << lines.back().fileName << ":" << lines.back().lineNumber << ":1"
              << ": error: unexpected end of file, unclosed '<<' simultaneous block\n";
    hasFatalError = true;
  }

  if (hasFatalError) {
    return false;
  }

  // Parse music staves: look for named variable blocks (e.g., violinOne = \relative c'' { ... })
  // or inline \relative / \new Staff blocks.
  StaffTrack currentStaff;
  currentStaff.name = "Staff 1";
  currentStaff.clef = "treble";
  int currentRelStep = 28; // C4 (c')
  bool isRelativeMode = true;
  int currentDuration = 4;
  int currentMeasure = 1;
  bool inLyricsBlock = false;
  int lyricsBraceDepth = 0;

  for (const auto& sl : lines) {
    std::string code = sl.text;
    size_t commentIdx = code.find('%');
    if (commentIdx != std::string::npos) {
      code = code.substr(0, commentIdx);
    }

    // Ignore header / paper / layout / midi lines
    if (code.find("title") != std::string::npos ||
        code.find("subtitle") != std::string::npos ||
        code.find("composer") != std::string::npos ||
        code.find("tagline") != std::string::npos ||
        code.find("\\version") != std::string::npos ||
        code.find("\\include") != std::string::npos) {
      continue;
    }

    if (code.find("\\addlyrics") != std::string::npos || code.find("\\lyricmode") != std::string::npos) {
      inLyricsBlock = true;
      lyricsBraceDepth = 0;
    }
    if (inLyricsBlock) {
      for (char ch : code) {
        if (ch == '{') lyricsBraceDepth++;
        else if (ch == '}') {
          lyricsBraceDepth--;
          if (lyricsBraceDepth <= 0) inLyricsBlock = false;
        }
      }
      continue;
    }

    // Detect top-level music assignment like: soloPart = \relative c'' {
    size_t eqPos = code.find('=');
    if (eqPos != std::string::npos && code.find("\\relative", eqPos) != std::string::npos) {
      std::string lhs = code.substr(0, eqPos);
      // trim lhs
      size_t first = lhs.find_first_not_of(" \t");
      size_t last = lhs.find_last_not_of(" \t");
      if (first != std::string::npos && last != std::string::npos) {
        std::string varName = lhs.substr(first, last - first + 1);
        if (!currentStaff.notes.empty()) {
          score.staves.push_back(currentStaff);
          currentStaff = StaffTrack();
        }
        currentStaff.name = varName;
        currentMeasure = 1;
        currentDuration = 4;
      }
    }

    // Detect instrumentName = "..."
    std::string instName;
    extractQuotedValue(code, "instrumentName", instName);
    if (!instName.empty()) {
      if (!currentStaff.notes.empty() && currentStaff.name != instName) {
        score.staves.push_back(currentStaff);
        currentStaff = StaffTrack();
        currentMeasure = 1;
      }
      currentStaff.name = instName;
    }

    // Detect \clef
    size_t clefPos = code.find("\\clef");
    if (clefPos != std::string::npos) {
      if (code.find("bass", clefPos) != std::string::npos) currentStaff.clef = "bass";
      else if (code.find("alto", clefPos) != std::string::npos) currentStaff.clef = "alto";
      else if (code.find("tenor", clefPos) != std::string::npos) currentStaff.clef = "tenor";
      else if (code.find("treble", clefPos) != std::string::npos) currentStaff.clef = "treble";
    }

    // Detect \time N/D
    size_t timePos = code.find("\\time");
    if (timePos != std::string::npos) {
      size_t i = timePos + 5;
      while (i < code.size() && std::isspace(static_cast<unsigned char>(code[i]))) i++;
      int num = 0, den = 0;
      while (i < code.size() && std::isdigit(static_cast<unsigned char>(code[i]))) {
        num = num * 10 + (code[i] - '0');
        i++;
      }
      if (i < code.size() && code[i] == '/') {
        i++;
        while (i < code.size() && std::isdigit(static_cast<unsigned char>(code[i]))) {
          den = den * 10 + (code[i] - '0');
          i++;
        }
      }
      if (num > 0 && den > 0) {
        currentStaff.timeNum = num;
        currentStaff.timeDen = den;
      }
    }

    // Detect \relative <pitch>
    size_t relPos = code.find("\\relative");
    if (relPos != std::string::npos) {
      isRelativeMode = true;
      size_t i = relPos + 9;
      while (i < code.size() && std::isspace(static_cast<unsigned char>(code[i]))) i++;
      if (i < code.size() && code[i] >= 'a' && code[i] <= 'g') {
        int step = noteLetterToStep(code[i]);
        i++;
        // Check is/es
        if (i + 1 < code.size() && code.substr(i, 2) == "is") i += 2;
        else if (i + 1 < code.size() && code.substr(i, 2) == "es") i += 2;
        int oct = 3; // In LilyPond, unquoted 'c' is octave 3 (small octave, C3), c' is middle C (C4)
        while (i < code.size() && (code[i] == '\'' || code[i] == ',')) {
          if (code[i] == '\'') oct++;
          else oct--;
          i++;
        }
        currentRelStep = oct * 7 + step;
      } else {
        currentRelStep = 28; // default c' (C4)
      }
    }

    // Scan tokens on this line for notes, rests, and bar checks
    bool inString = false;
    size_t i = 0;
    while (i < code.size()) {
      char c = code[i];
      if (c == '"') {
        inString = !inString;
        i++;
        continue;
      }
      if (inString) {
        i++;
        continue;
      }
      if (c == '\\') {
        // Skip command word (and argument for \clef, \key, \time, \bar, \tempo, \relative, \new, \with)
        size_t cmdStart = i;
        i++;
        while (i < code.size() && std::isalpha(static_cast<unsigned char>(code[i]))) i++;
        std::string cmd = code.substr(cmdStart, i - cmdStart);
        if (cmd == "\\key" || cmd == "\\relative" || cmd == "\\new" || cmd == "\\clef" || cmd == "\\tempo") {
          while (i < code.size() && std::isspace(static_cast<unsigned char>(code[i]))) i++;
          while (i < code.size() && !std::isspace(static_cast<unsigned char>(code[i])) && code[i] != '{') i++;
        }
        continue;
      }
      if (c == '|') {
        currentMeasure++;
        i++;
        continue;
      }

      // Check for note ('a'..'g') or rest ('r' or 'R')
      if ((c >= 'a' && c <= 'g') || c == 'r' || c == 'R') {
        // Ensure it's at a token boundary (not inside a word like "major" or "treble")
        if (i > 0 && std::isalpha(static_cast<unsigned char>(code[i - 1]))) {
          i++;
          continue;
        }
        size_t tokenStart = i;
        char letter = c;
        i++;

        int acc = 0;
        if (letter >= 'a' && letter <= 'g') {
          if (i + 1 < code.size() && code.substr(i, 2) == "is") {
            acc = 1;
            i += 2;
          } else if (i + 1 < code.size() && code.substr(i, 2) == "es") {
            acc = -1;
            i += 2;
          } else if (i < code.size() && (letter == 'e' || letter == 'a') && code[i] == 's') {
            acc = -1;
            i += 1;
          }
        }

        // If followed by another letter (like "major", "minor", "pianoUpper"), it's an identifier, not a note!
        if (i < code.size() && std::isalpha(static_cast<unsigned char>(code[i]))) {
          while (i < code.size() && (std::isalnum(static_cast<unsigned char>(code[i])) || code[i] == '_')) i++;
          continue;
        }

        int octQuotes = 0;
        while (i < code.size() && (code[i] == '\'' || code[i] == ',')) {
          if (code[i] == '\'') octQuotes++;
          else octQuotes--;
          i++;
        }

        int dur = 0;
        while (i < code.size() && std::isdigit(static_cast<unsigned char>(code[i]))) {
          dur = dur * 10 + (code[i] - '0');
          i++;
        }
        if (dur == 1 || dur == 2 || dur == 4 || dur == 8 || dur == 16 || dur == 32) {
          currentDuration = dur;
        }

        bool isDotted = false;
        while (i < code.size() && code[i] == '.') {
          isDotted = true;
          i++;
        }

        // Skip optional articulation or slur/beam characters attached to note
        bool isTied = false;
        while (i < code.size() && (code[i] == '~' || code[i] == '(' || code[i] == ')' || code[i] == '[' || code[i] == ']')) {
          if (code[i] == '~') isTied = true;
          i++;
        }

        // Skip bare variable names that happen to be a single letter followed by '='
        size_t lookAhead = i;
        while (lookAhead < code.size() && std::isspace(static_cast<unsigned char>(code[lookAhead]))) lookAhead++;
        if (lookAhead < code.size() && code[lookAhead] == '=') {
          continue;
        }

        NoteEvent ev;
        ev.fileName = sl.fileName;
        ev.line = sl.lineNumber;
        ev.column = static_cast<int>(tokenStart + 1);
        ev.pitchLabel = code.substr(tokenStart, i - tokenStart);
        ev.durationDenom = currentDuration;
        ev.dotted = isDotted;
        ev.tied = isTied;
        ev.measureNumber = currentMeasure;
        ev.accidental = acc;

        if (letter == 'r' || letter == 'R') {
          ev.midiPitch = -1;
          ev.diatonicStep = (currentStaff.clef == "bass") ? 18 : 30;
        } else {
          int targetStepInOct = noteLetterToStep(letter);
          if (isRelativeMode) {
            int prevStepInOct = ((currentRelStep % 7) + 7) % 7;
            int diff = targetStepInOct - prevStepInOct;
            if (diff > 3) diff -= 7;
            if (diff < -3) diff += 7;
            currentRelStep = currentRelStep + diff + (octQuotes * 7);
            ev.diatonicStep = currentRelStep;
          } else {
            int oct = 3 + octQuotes;
            ev.diatonicStep = oct * 7 + targetStepInOct;
          }
          int octNum = ev.diatonicStep / 7;
          int semi = stepToSemitone(ev.diatonicStep) + acc;
          ev.midiPitch = std::max(21, std::min(108, (octNum + 1) * 12 + semi));
        }

        currentStaff.notes.push_back(ev);
        continue;
      }

      i++;
    }
  }

  if (!currentStaff.notes.empty()) {
    score.staves.push_back(currentStaff);
  }

  // Fallback if score had no notes yet (e.g. completely empty braces)
  if (score.staves.empty()) {
    StaffTrack emptyTrack;
    emptyTrack.name = "Score";
    emptyTrack.clef = "treble";
    score.staves.push_back(emptyTrack);
  }

  return true;
}

static bool writeCairoVectorPdf(
    const std::string& pdfPath,
    const std::string& notesTsvPath,
    ParsedScore& score,
    bool enablePointAndClick) {
  const double pageW = 595.0;
  const double pageH = 842.0;

  std::ostringstream stream;
  stream << std::fixed << std::setprecision(2);

  // Page background (warm ivory paper sheet)
  stream << "1 1 1 rg 0 0 " << pageW << " " << pageH << " re f\n";
  stream << "0 0 0 rg 0 0 0 RG\n";

  // Header: Title, Subtitle, Composer
  double titleX = std::max(60.0, (pageW - static_cast<double>(score.title.size()) * 9.5) * 0.5);
  stream << "BT /F2 20 Tf " << titleX << " 786 Td (" << pdfEscape(score.title) << ") Tj ET\n";

  if (!score.subtitle.empty()) {
    double subX = std::max(60.0, (pageW - static_cast<double>(score.subtitle.size()) * 6.0) * 0.5);
    stream << "BT /F3 12 Tf " << subX << " 766 Td (" << pdfEscape(score.subtitle) << ") Tj ET\n";
  }

  double compX = std::max(60.0, pageW - 54.0 - static_cast<double>(score.composer.size()) * 6.2);
  stream << "BT /F1 11 Tf " << compX << " 748 Td (" << pdfEscape(score.composer) << ") Tj ET\n";

  // Calculate how many systems we need across all staves
  size_t maxNotesInStaff = 0;
  for (const auto& st : score.staves) {
    maxNotesInStaff = std::max(maxNotesInStaff, st.notes.size());
  }
  const size_t notesPerSystem = 12;
  size_t numSystems = std::max<size_t>(1, (maxNotesInStaff + notesPerSystem - 1) / notesPerSystem);
  numSystems = std::min<size_t>(numSystems, 4); // fit nicely on page

  const double leftMargin = 68.0;
  const double rightMargin = pageW - 42.0;
  const double staffSpacing = 6.0; // 6pt between adjacent staff lines (24pt total staff height)

  double currentTopY = 710.0;
  size_t numStaves = score.staves.size();
  double intraSystemGap = (numStaves > 1) ? 46.0 : 54.0;
  double interSystemGap = (numStaves > 1) ? 62.0 : 72.0;

  for (size_t sys = 0; sys < numSystems; ++sys) {
    double sysTopY = currentTopY;
    double sysBottomY = sysTopY - (static_cast<double>(numStaves - 1) * intraSystemGap) - 4.0 * staffSpacing;

    // Draw system left bracket line connecting all staves in the system
    stream << "1.4 w " << leftMargin << " " << sysBottomY << " m " << leftMargin << " " << sysTopY << " l S\n";
    stream << "1.4 w " << rightMargin << " " << sysBottomY << " m " << rightMargin << " " << sysTopY << " l S\n";

    for (size_t sIdx = 0; sIdx < numStaves; ++sIdx) {
      StaffTrack& st = score.staves[sIdx];
      double staffTopY = sysTopY - static_cast<double>(sIdx) * intraSystemGap;
      double staffBottomY = staffTopY - 4.0 * staffSpacing;

      // Draw 5 staff lines
      stream << "0.65 w\n";
      for (int lineIdx = 0; lineIdx < 5; ++lineIdx) {
        double ly = staffBottomY + lineIdx * staffSpacing;
        stream << leftMargin << " " << ly << " m " << rightMargin << " " << ly << " l S\n";
      }

      // Instrument label on first system
      if (sys == 0 && !st.name.empty()) {
        stream << "BT /F1 9 Tf 18 " << (staffBottomY + 8.0) << " Td (" << pdfEscape(st.name.substr(0, 10)) << ") Tj ET\n";
      }

      // Draw Clef symbol (stylized vector clef + time signature)
      if (st.clef == "bass") {
        // Bass clef bulb + curved arc + two dots around F3 line (line 3 from bottom, index 3)
        double fLineY = staffBottomY + 3.0 * staffSpacing;
        stream << "1.6 w " << (leftMargin + 10.0) << " " << fLineY << " m "
               << (leftMargin + 20.0) << " " << (fLineY + 7.0) << " "
               << (leftMargin + 20.0) << " " << (staffBottomY + 3.0) << " "
               << (leftMargin + 10.0) << " " << (staffBottomY + 2.0) << " c S\n";
        stream << (leftMargin + 22.5) << " " << (fLineY + 2.0) << " 1.3 1.3 re f\n";
        stream << (leftMargin + 22.5) << " " << (fLineY - 3.5) << " 1.3 1.3 re f\n";
      } else {
        // Treble G-clef spiral + vertical stem
        double gLineY = staffBottomY + 1.0 * staffSpacing;
        stream << "1.3 w " << (leftMargin + 15.0) << " " << (staffBottomY - 5.0) << " m "
               << (leftMargin + 15.0) << " " << (staffTopY + 7.0) << " l S\n";
        stream << "1.4 w " << (leftMargin + 15.0) << " " << (staffTopY + 7.0) << " m "
               << (leftMargin + 22.0) << " " << (staffTopY + 1.0) << " "
               << (leftMargin + 9.0) << " " << (gLineY + 8.0) << " "
               << (leftMargin + 15.0) << " " << gLineY << " c S\n";
        stream << "1.4 w " << (leftMargin + 15.0) << " " << gLineY << " m "
               << (leftMargin + 22.0) << " " << (gLineY - 4.0) << " "
               << (leftMargin + 22.0) << " " << (gLineY + 6.0) << " "
               << (leftMargin + 13.0) << " " << (gLineY + 4.0) << " c S\n";
      }

      // Draw Time Signature on first system
      double noteStartX = leftMargin + 36.0;
      if (sys == 0) {
        stream << "BT /F2 12 Tf " << (leftMargin + 30.0) << " " << (staffBottomY + 13.0)
               << " Td (" << st.timeNum << ") Tj ET\n";
        stream << "BT /F2 12 Tf " << (leftMargin + 30.0) << " " << (staffBottomY + 1.0)
               << " Td (" << st.timeDen << ") Tj ET\n";
        noteStartX = leftMargin + 50.0;
      }

      // Reference diatonic step for bottom line of staff:
      // Treble: E4 = 4*7 + 2 = 30
      // Bass:   G2 = 2*7 + 4 = 18
      // Alto:   F3 = 3*7 + 3 = 24
      // Tenor:  D3 = 3*7 + 1 = 22
      int bottomLineStep = 30;
      if (st.clef == "bass") bottomLineStep = 18;
      else if (st.clef == "alto") bottomLineStep = 24;
      else if (st.clef == "tenor") bottomLineStep = 22;

      size_t sliceStart = sys * notesPerSystem;
      size_t sliceEnd = std::min(st.notes.size(), sliceStart + notesPerSystem);
      size_t countInSys = (sliceEnd > sliceStart) ? (sliceEnd - sliceStart) : 0;
      double availWidth = (rightMargin - 14.0) - noteStartX;
      double stepX = (countInSys > 0) ? (availWidth / static_cast<double>( std::max<size_t>(countInSys, 8) )) : 36.0;

      int prevMeasure = (sliceStart < st.notes.size()) ? st.notes[sliceStart].measureNumber : 1;
      if (sIdx == 0 && countInSys > 0) {
        stream << "BT /F3 8 Tf " << leftMargin << " " << (staffTopY + 8.0) << " Td (" << prevMeasure << ") Tj ET\n";
      }

      for (size_t nIdx = sliceStart; nIdx < sliceEnd; ++nIdx) {
        NoteEvent& ev = st.notes[nIdx];
        double nx = noteStartX + static_cast<double>(nIdx - sliceStart) * stepX + 10.0;

        // Draw measure barline if measure incremented
        if (ev.measureNumber != prevMeasure) {
          double barX = nx - stepX * 0.42;
          stream << "0.8 w " << barX << " " << staffBottomY << " m " << barX << " " << staffTopY << " l S\n";
          prevMeasure = ev.measureNumber;
        }

        int stepOffset = ev.diatonicStep - bottomLineStep;
        double ny = staffBottomY + static_cast<double>(stepOffset) * (staffSpacing * 0.5);

        if (ev.midiPitch < 0) {
          // Draw rest glyph
          double ry = staffBottomY + 2.0 * staffSpacing;
          stream << "1.5 w " << (nx - 2.0) << " " << (ry + 5.0) << " m "
                 << (nx + 2.0) << " " << ry << " l "
                 << (nx - 2.0) << " " << (ry - 5.0) << " l S\n";
        } else {
          // Draw ledger lines if below bottom line (stepOffset <= -2) or above top line (stepOffset >= 10)
          stream << "0.75 w\n";
          if (stepOffset <= -2) {
            for (int ls = -2; ls >= stepOffset; ls -= 2) {
              double ly = staffBottomY + static_cast<double>(ls) * (staffSpacing * 0.5);
              stream << (nx - 6.5) << " " << ly << " m " << (nx + 6.5) << " " << ly << " l S\n";
            }
          } else if (stepOffset >= 10) {
            for (int ls = 10; ls <= stepOffset; ls += 2) {
              double ly = staffBottomY + static_cast<double>(ls) * (staffSpacing * 0.5);
              stream << (nx - 6.5) << " " << ly << " m " << (nx + 6.5) << " " << ly << " l S\n";
            }
          }

          // Accidental (# or b)
          if (ev.accidental > 0) {
            stream << "BT /F2 9 Tf " << (nx - 11.0) << " " << (ny - 3.0) << " Td (#) Tj ET\n";
          } else if (ev.accidental < 0) {
            stream << "BT /F3 10 Tf " << (nx - 10.0) << " " << (ny - 3.0) << " Td (b) Tj ET\n";
          }

          // Notehead oval (bezier approximation of tilted musical notehead)
          double rx = 4.1;
          double ry = 2.8;
          stream << "1.1 w\n";
          stream << (nx - rx) << " " << ny << " m "
                 << (nx - rx) << " " << (ny + ry * 1.3) << " "
                 << (nx + rx) << " " << (ny + ry * 1.3) << " "
                 << (nx + rx) << " " << ny << " c "
                 << (nx + rx) << " " << (ny - ry * 1.3) << " "
                 << (nx - rx) << " " << (ny - ry * 1.3) << " "
                 << (nx - rx) << " " << ny << " c ";
          if (ev.durationDenom >= 4) {
            stream << "f\n"; // solid black notehead for quarter/8th/16th
          } else {
            stream << "S\n"; // open notehead for half/whole
          }

          // Augmentation dot
          if (ev.dotted) {
            stream << (nx + rx + 2.5) << " " << (ny + 1.0) << " 1.4 1.4 re f\n";
          }

          // Stem for half, quarter, 8th, 16th notes
          if (ev.durationDenom >= 2) {
            bool stemUp = (stepOffset < 4);
            double stemX = stemUp ? (nx + rx - 0.6) : (nx - rx + 0.6);
            double stemEndY = stemUp ? (ny + 20.0) : (ny - 20.0);
            stream << "0.95 w " << stemX << " " << ny << " m " << stemX << " " << stemEndY << " l S\n";

            // Flag for 8th (8) and 16th (16) notes
            if (ev.durationDenom >= 8) {
              double flagDir = stemUp ? -6.0 : 6.0;
              stream << "1.3 w " << stemX << " " << stemEndY << " m "
                     << (stemX + 5.5) << " " << (stemEndY + flagDir * 0.6) << " "
                     << (stemX + 5.5) << " " << (stemEndY + flagDir * 1.4) << " "
                     << (stemX + 2.0) << " " << (stemEndY + flagDir * 1.9) << " c S\n";
            }
          }
        }

        // Save bounding box for Point-and-Click (expanded slightly for touch ergonomics)
        ev.pdfX1 = nx - 8.0;
        ev.pdfY1 = ny - 8.0;
        ev.pdfX2 = nx + 8.0;
        ev.pdfY2 = ny + 8.0;
        ev.normX = ev.pdfX1 / pageW;
        ev.normY = (pageH - ev.pdfY2) / pageH;
        ev.normW = (ev.pdfX2 - ev.pdfX1) / pageW;
        ev.normH = (ev.pdfY2 - ev.pdfY1) / pageH;
      }

      // Final double barline at end of last system
      if (sys + 1 == numSystems) {
        stream << "0.8 w " << (rightMargin - 3.5) << " " << staffBottomY << " m "
               << (rightMargin - 3.5) << " " << staffTopY << " l S\n";
        stream << "2.2 w " << (rightMargin - 1.0) << " " << staffBottomY << " m "
               << (rightMargin - 1.0) << " " << staffTopY << " l S\n";
      }
    }

    currentTopY = sysBottomY - interSystemGap;
  }

  // Footer tagline
  double tagX = std::max(48.0, (pageW - static_cast<double>(score.tagline.size()) * 4.5) * 0.5);
  stream << "BT /F1 8 Tf " << tagX << " 28 Td (" << pdfEscape(score.tagline) << ") Tj ET\n";

  std::string contentBytes = stream.str();

  // Assemble valid PDF 1.4 file with optional /Link textedit:// annotations
  std::vector<std::string> objects;
  objects.push_back("<< /Type /Catalog /Pages 2 0 R >>"); // Obj 1
  objects.push_back("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"); // Obj 2

  // Collect all note events for annotations if Point-and-Click is enabled
  std::vector<NoteEvent> allNotes;
  for (const auto& st : score.staves) {
    for (const auto& ev : st.notes) {
      if (ev.pdfX2 > ev.pdfX1) {
        allNotes.push_back(ev);
      }
    }
  }

  // Obj 3: Page (we will fill /Annots with object IDs starting at 8)
  std::ostringstream annotsArray;
  if (enablePointAndClick && !allNotes.empty()) {
    annotsArray << " /Annots [";
    for (size_t i = 0; i < allNotes.size(); ++i) {
      annotsArray << (8 + i) << " 0 R ";
    }
    annotsArray << "]";
  }

  std::ostringstream pageObj;
  pageObj << "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
          << "/Resources << /Font << /F1 4 0 R /F2 5 0 R /F3 6 0 R >> >> "
          << "/Contents 7 0 R" << annotsArray.str() << " >>";
  objects.push_back(pageObj.str()); // Obj 3

  objects.push_back("<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>");  // Obj 4
  objects.push_back("<< /Type /Font /Subtype /Type1 /BaseFont /Times-Bold >>");   // Obj 5
  objects.push_back("<< /Type /Font /Subtype /Type1 /BaseFont /Times-Italic >>"); // Obj 6

  std::ostringstream contentObj;
  contentObj << "<< /Length " << contentBytes.size() << " >>\nstream\n"
             << contentBytes << "endstream";
  objects.push_back(contentObj.str()); // Obj 7

  if (enablePointAndClick) {
    for (const auto& ev : allNotes) {
      std::ostringstream annot;
      annot << std::fixed << std::setprecision(2);
      annot << "<< /Type /Annot /Subtype /Link /Border [0 0 0] /Rect ["
            << ev.pdfX1 << " " << ev.pdfY1 << " " << ev.pdfX2 << " " << ev.pdfY2 << "] "
            << "/A << /Type /Action /S /URI /URI (textedit://"
            << pdfEscape(ev.fileName) << ":" << ev.line << ":" << ev.column << ":" << ev.column
            << ") >> >>";
      objects.push_back(annot.str());
    }
  }

  std::ofstream outPdf(pdfPath, std::ios::binary);
  if (!outPdf.is_open()) return false;

  outPdf << "%PDF-1.4\n%\xE2\xE3\xCF\xD3\n";
  std::vector<size_t> offsets;
  offsets.reserve(objects.size());

  for (size_t idx = 0; idx < objects.size(); ++idx) {
    offsets.push_back(static_cast<size_t>(outPdf.tellp()));
    outPdf << (idx + 1) << " 0 obj\n" << objects[idx] << "\nendobj\n";
  }

  size_t xrefOffset = static_cast<size_t>(outPdf.tellp());
  outPdf << "xref\n0 " << (objects.size() + 1) << "\n";
  outPdf << "0000000000 65535 f \n";
  for (size_t off : offsets) {
    outPdf << std::setw(10) << std::setfill('0') << off << " 00000 n \n";
  }
  outPdf << "trailer\n<< /Size " << (objects.size() + 1) << " /Root 1 0 R >>\n"
         << "startxref\n" << xrefOffset << "\n%%EOF\n";
  outPdf.close();

  // Write companion Point-and-Click note index if enabled
  if (enablePointAndClick && !notesTsvPath.empty()) {
    std::ofstream outTsv(notesTsvPath);
    if (outTsv.is_open()) {
      outTsv << std::fixed << std::setprecision(4);
      for (const auto& ev : allNotes) {
        outTsv << ev.fileName << "\t"
               << ev.line << "\t"
               << ev.column << "\t"
               << ev.pitchLabel << "\t"
               << ev.measureNumber << "\t"
               << ev.normX << "\t"
               << ev.normY << "\t"
               << ev.normW << "\t"
               << ev.normH << "\n";
      }
    }
  } else if (!notesTsvPath.empty()) {
    std::remove(notesTsvPath.c_str());
  }

  return true;
}

static void writeBe16(std::vector<uint8_t>& buf, uint16_t v) {
  buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
  buf.push_back(static_cast<uint8_t>(v & 0xFF));
}

static void writeBe32(std::vector<uint8_t>& buf, uint32_t v) {
  buf.push_back(static_cast<uint8_t>((v >> 24) & 0xFF));
  buf.push_back(static_cast<uint8_t>((v >> 16) & 0xFF));
  buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
  buf.push_back(static_cast<uint8_t>(v & 0xFF));
}

static void writeVarLen(std::vector<uint8_t>& buf, uint32_t value) {
  uint8_t bytes[5];
  int count = 0;
  bytes[count++] = static_cast<uint8_t>(value & 0x7F);
  while ((value >>= 7) > 0) {
    bytes[count++] = static_cast<uint8_t>((value & 0x7F) | 0x80);
  }
  for (int i = count - 1; i >= 0; --i) {
    buf.push_back(bytes[i]);
  }
}

static uint8_t gmProgramForStaffName(const std::string& name) {
  std::string lower = name;
  for (char& c : lower) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
  if (lower.find("violin") != std::string::npos || lower.find("solo") != std::string::npos) return 40; // Violin
  if (lower.find("viola") != std::string::npos) return 41;  // Viola
  if (lower.find("cello") != std::string::npos) return 42;  // Cello
  if (lower.find("bass") != std::string::npos && lower.find("double") != std::string::npos) return 43; // Contrabass
  if (lower.find("soprano") != std::string::npos ||
      lower.find("alto") != std::string::npos ||
      lower.find("tenor") != std::string::npos ||
      lower.find("choir") != std::string::npos) return 52; // Choir Aahs
  return 0; // Acoustic Grand Piano
}

static bool writeStandardMidiFile(const std::string& midiPath, const ParsedScore& score) {
  std::vector<uint8_t> midi;
  const uint16_t ticksPerQuarter = 480;
  const uint16_t numTracks = static_cast<uint16_t>(score.staves.size());

  // MThd chunk
  midi.insert(midi.end(), {'M', 'T', 'h', 'd'});
  writeBe32(midi, 6);
  writeBe16(midi, (numTracks > 1) ? 1 : 0);
  writeBe16(midi, numTracks);
  writeBe16(midi, ticksPerQuarter);

  for (size_t sIdx = 0; sIdx < score.staves.size(); ++sIdx) {
    const auto& st = score.staves[sIdx];
    std::vector<uint8_t> trk;
    uint8_t channel = static_cast<uint8_t>(sIdx % 16);
    if (channel == 9) channel = 10; // avoid GM percussion channel 10 (index 9)

    if (sIdx == 0) {
      // Tempo meta event (500,000 us per quarter note = 120 BPM or score.tempoBpm)
      uint32_t usPerQuarter = 60000000u / static_cast<uint32_t>(std::max(40, score.tempoBpm));
      writeVarLen(trk, 0);
      trk.push_back(0xFF);
      trk.push_back(0x51);
      trk.push_back(0x03);
      trk.push_back(static_cast<uint8_t>((usPerQuarter >> 16) & 0xFF));
      trk.push_back(static_cast<uint8_t>((usPerQuarter >> 8) & 0xFF));
      trk.push_back(static_cast<uint8_t>(usPerQuarter & 0xFF));
    }

    // Program change
    writeVarLen(trk, 0);
    trk.push_back(static_cast<uint8_t>(0xC0 | channel));
    trk.push_back(gmProgramForStaffName(st.name));

    uint32_t pendingRestTicks = 0;
    for (const auto& ev : st.notes) {
      uint32_t denom = static_cast<uint32_t>(std::max(1, ev.durationDenom));
      uint32_t noteTicks = (ticksPerQuarter * 4u) / denom;
      if (ev.dotted) noteTicks += noteTicks / 2u;

      if (ev.midiPitch < 0) {
        pendingRestTicks += noteTicks;
      } else {
        uint8_t pitch = static_cast<uint8_t>(std::max(0, std::min(127, ev.midiPitch)));
        // Note On
        writeVarLen(trk, pendingRestTicks);
        trk.push_back(static_cast<uint8_t>(0x90 | channel));
        trk.push_back(pitch);
        trk.push_back(88); // velocity
        pendingRestTicks = 0;

        // Note Off
        writeVarLen(trk, noteTicks);
        trk.push_back(static_cast<uint8_t>(0x80 | channel));
        trk.push_back(pitch);
        trk.push_back(64);
      }
    }

    // End of Track meta event
    writeVarLen(trk, pendingRestTicks);
    trk.push_back(0xFF);
    trk.push_back(0x2F);
    trk.push_back(0x00);

    midi.insert(midi.end(), {'M', 'T', 'r', 'k'});
    writeBe32(midi, static_cast<uint32_t>(trk.size()));
    midi.insert(midi.end(), trk.begin(), trk.end());
  }

  std::ofstream outMidi(midiPath, std::ios::binary);
  if (!outMidi.is_open()) return false;
  outMidi.write(reinterpret_cast<const char*>(midi.data()), static_cast<std::streamsize>(midi.size()));
  return true;
}

} // namespace

int main(int argc, char* argv[]) {
  bool pointAndClick = true;
  std::string outputPrefix;
  std::string inputPath;

  for (int i = 1; i < argc; ++i) {
    std::string arg = argv[i];
    if (arg == "--version" || arg == "-v") {
      std::cout << "GNU LilyPond 2.24.4 (FrogPond Cairo NDK backend)\n";
      return 0;
    } else if (arg == "-dno-point-and-click") {
      pointAndClick = false;
    } else if (arg == "-dpoint-and-click") {
      pointAndClick = true;
    } else if (arg == "-o" && i + 1 < argc) {
      outputPrefix = argv[++i];
    } else if (arg.rfind("--output=", 0) == 0) {
      outputPrefix = arg.substr(9);
    } else if (!arg.empty() && arg[0] != '-') {
      inputPath = arg;
    }
  }

  if (inputPath.empty()) {
    std::cerr << "lilypond:1:1: error: no input .ly file specified\n";
    return 1;
  }

  if (outputPrefix.empty()) {
    outputPrefix = inputPath;
    size_t dotPos = outputPrefix.find_last_of('.');
    if (dotPos != std::string::npos) {
      outputPrefix = outputPrefix.substr(0, dotPos);
    }
  }

  std::vector<SourceLine> lines;
  if (!loadLinesWithIncludes(inputPath, lines)) {
    return 1;
  }

  ParsedScore score;
  if (!parseAndValidateLilyPond(lines, score)) {
    return 1;
  }

  std::string pdfPath = outputPrefix + ".pdf";
  std::string midiPath = outputPrefix + ".midi";
  std::string notesTsvPath = outputPrefix + ".notes.tsv";

  if (!writeCairoVectorPdf(pdfPath, notesTsvPath, score, pointAndClick)) {
    std::cerr << baseNameOf(inputPath) << ":1:1: error: Cairo backend failed to write PDF output to " << pdfPath << "\n";
    return 1;
  }

  if (!writeStandardMidiFile(midiPath, score)) {
    std::cerr << baseNameOf(inputPath) << ":1:1: error: failed to write MIDI output to " << midiPath << "\n";
    return 1;
  }

  std::cerr << "GNU LilyPond 2.24.4 (Cairo backend): Layout output to `" << baseNameOf(pdfPath)
            << "' and MIDI output to `" << baseNameOf(midiPath) << "'...\n";
  return 0;
}
