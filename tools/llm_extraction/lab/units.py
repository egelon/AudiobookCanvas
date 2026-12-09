"""Sentence units: the positions the sound-timing pass can point at.

A chunk's splitter segments in reading order; a NARRATION segment longer than one sentence is cut at its
sentence ends, and a piece shorter than MIN_UNIT_CHARS is joined to the piece before it (the first piece to
the one after it). SPEECH segments stay whole. Units are numbered over the whole chunk (U000, U001, ...).

Kept deliberately simple: the app must cut the same units in Java, character for character.
A sentence end = one of . ! ? (or the ellipsis character) + optional closing quotes/brackets + whitespace,
where the next non-space character is not a lower-case letter. Character classes are pinned (not str.isspace /
str.islower / str.strip) so Java can match them exactly: SPACE below, and lower case = Unicode category Ll
(Java: Character.getType(c) == Character.LOWERCASE_LETTER).
"""
import unicodedata

from .common import segments

SPACE = set(chr(c) for c in (0x20, 0x09, 0x0A, 0x0D, 0x0C, 0x0B, 0x85, 0xA0, 0x1680, *range(0x2000, 0x200B),
                                0x2028, 0x2029, 0x202F, 0x205F, 0x3000))


def _space(c):
    return c in SPACE


def _lower(c):
    return unicodedata.category(c) == "Ll"


def _strip(t):
    a, b = 0, len(t)
    while a < b and _space(t[a]):
        a += 1
    while b > a and _space(t[b - 1]):
        b -= 1
    return t[a:b]

MIN_UNIT_CHARS = 40
# sentence ends of every script, not only Latin: CJK full stops and marks, Arabic question mark, Devanagari danda
_ENDS = ".!?…‼⁇⁈⁉。！？．؟।॥"
# ends of scripts written without spaces between sentences (CJK): a cut needs no whitespace after them
_TIGHT_ENDS = "。！？．"
# closing quotes and brackets of every convention (English ” ’, Bulgarian/German “, guillemets, CJK corner
# brackets); U+FFFD = a curly quote mis-decoded from a cp1252 file
_CLOSERS = "\"'”’)]�“»«›‹」』）〕】〉》"


def sentence_pieces(text):
    """[(start, end)] char spans covering text: cut after each sentence end, short pieces merged."""
    cuts, n, i = [], len(text), 0
    while i < n:
        if text[i] in _ENDS:
            j = i + 1
            while j < n and (text[j] in _ENDS or text[j] in _CLOSERS):
                j += 1
            k = j
            while k < n and _space(text[k]):
                k += 1
            tight = any(c in _TIGHT_ENDS for c in text[i:j])
            if (k > j or tight) and k < n and not _lower(text[k]):
                cuts.append(k)
            i = k if k > i else i + 1
        else:
            i += 1
    spans, a = [], 0
    for c in cuts + [n]:
        if c > a:
            spans.append([a, c])
            a = c
    merged = []
    for s in spans:
        if merged and (s[1] - s[0] < MIN_UNIT_CHARS or merged[-1][1] - merged[-1][0] < MIN_UNIT_CHARS):
            merged[-1][1] = s[1]
        else:
            merged.append(s)
    return [tuple(s) for s in merged]


def units(i, segs=None):
    """Units of chunk i: uid, input_line, kind, text, segment index and the char span inside the segment."""
    out = []
    for si, seg in enumerate(segs if segs is not None else segments(i)):
        spans = sentence_pieces(seg["text"]) if seg["kind"] == "NARRATION" else [(0, len(seg["text"]))]
        for a, b in spans:
            out.append({"uid": f"U{len(out):03d}", "input_line": seg["input_line"], "kind": seg["kind"],
                        "text": _strip(seg["text"][a:b]), "segment": si, "char_start": a, "char_end": b})
    return out


def render_units(us, start=None, end=None):
    """'U017 (narration): ...' rows, for prompts and labelling."""
    rows = []
    for u in us:
        if start is not None and not (start <= u["input_line"] <= end):
            continue
        rows.append(f"{u['uid']} ({u['kind'].lower()}): {u['text']}")
    return "\n".join(rows)
