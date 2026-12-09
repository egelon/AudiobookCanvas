"""Turns one PDNC novel into the lab's reference + segments files, with HUMAN speaker labels.

PDNC = Project Dialogism Novel Corpus (github.com/Priya22/project-dialogism-novel-corpus, CC-BY 4.0):
per novel the text, every quotation with its speaker / addressees / type (explicit, anaphoric, implicit),
and the character list with aliases. Clone it anywhere OUTSIDE this repo.

python -I pdnc_prepare.py <pdnc clone dir> <NovelFolder>|all [--tokens 2500] [--suffix _lf]
Writes data/reference_pdnc_<NovelFolder>.json and data/segments_pdnc_<NovelFolder>.json (gitignored: they
quote the novel). Then run any lab script with LAB_BOOK=pdnc_<NovelFolder>.

What it does, in the app's order:
- the Gutenberg hard line wraps are turned into spaces in place (same length, so PDNC's offsets stay valid);
  a blank line stays a paragraph break;
- whole paragraphs are packed into chunks of --tokens (the app's default budget, ~4 characters per token,
  TextFileRepository.GetSanitisedChunks);
- each chunk is cut into SPEECH / NARRATION by the app's own DialogueSplitter (SplitDump.java, needs a
  JDK 11+: JAVA_HOME or javac on PATH);
- the reference holds one entry per PDNC sub-quotation (span, speaker, quote type). A speech line the
  splitter found that PDNC did not annotate has no entry and is not scored; neither is a quotation PDNC gives
  to a placeholder ('_group', '_unknowable', '_narr', 'Unknowable'), and those are not in the cast.
"""
import ast, csv, json, math, os, re, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(ROOT))
SPLITTER = os.path.join(REPO, "app", "src", "main", "java", "com", "nimbusbg", "audiobookcanvas", "util",
                        "DialogueSplitter.java")
PRONOUNS = {"i", "me", "you", "he", "him", "his", "she", "her", "hers", "it", "we", "us", "they", "them", "my"}
csv.field_size_limit(10 ** 9)


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


def unwrap(text):
    """A line break inside a paragraph becomes a space; a break next to a blank line stays. Same length.
    A CRLF wrap too (the PDNC texts are CRLF): both characters become spaces. Before --suffix _lf data, the CR stayed
    and the splitter (a line break always ends a segment) cut every wrapped line, quotes included."""
    lines = text.split("\n")
    out = []
    for k, ln in enumerate(lines[:-1]):
        keep = not ln.strip() or not lines[k + 1].strip()
        if not keep and ln.endswith("\r"):
            ln = ln[:-1] + " "
        out.append(ln + ("\n" if keep else " "))
    out.append(lines[-1])
    return "".join(out)


def paragraphs(text):
    """[start, end) of every run of non-blank lines."""
    out, pos, start = [], 0, None
    for ln in text.split("\n"):
        if ln.strip():
            start = pos if start is None else start
            end = pos + len(ln)
        elif start is not None:
            out.append((start, end))
            start = None
        pos += len(ln) + 1
    if start is not None:
        out.append((start, end))
    return out


def pack(text, paras, budget):
    """Chunks of whole paragraphs under the token budget (the app's estimate: 4 characters per token)."""
    chunks, a, tok = [], None, 0
    for s, e in paras:
        t = math.ceil((e - s) / 4.0)
        if a is not None and tok + t > budget:
            chunks.append((a, last))
            a, tok = None, 0
        a = s if a is None else a
        last, tok = e, tok + t
    if a is not None:
        chunks.append((a, last))
    return chunks


_JAVA = {}


def split_chunks(path, chunks, language="en"):
    """{chunk index: [(kind, start, end)]} from the app's DialogueSplitter."""
    home = os.environ.get("JAVA_HOME")
    tool = lambda n: os.path.join(home, "bin", n) if home else n
    if "dir" not in _JAVA:
        _JAVA["dir"] = tempfile.mkdtemp(prefix="splitdump_")
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-nowarn", "-d", _JAVA["dir"], SPLITTER,
                        os.path.join(ROOT, "SplitDump.java")], check=True)
    env = {k: v for k, v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    res = subprocess.run([tool("java"), "-cp", _JAVA["dir"], "SplitDump", path, language],
                         input="".join(f"{a} {b}\n" for a, b in chunks).encode(), stdout=subprocess.PIPE,
                         check=True, env=env)
    out = {}
    for row in res.stdout.decode("utf-8").splitlines():
        i, kind, a, b = row.split("\t")
        out.setdefault(int(i), []).append((kind, int(a), int(b)))
    return out


def gender(g):
    return {"M": "male", "F": "female"}.get((g or "").strip(), "unknown")


def pseudo(name):
    """PDNC's placeholders, not people: '_group', '_unknowable', '_narr', 'Unknowable'."""
    n = (name or "").strip().lower()
    return n.startswith("_") or n == "unknowable"


def load_cast(d):
    cast = []
    for r in csv.DictReader(open(os.path.join(d, "character_info.csv"), encoding="utf-8")):
        main = r["Main Name"].strip()
        if pseudo(main):
            continue
        try:
            al = sorted({a.strip() for a in ast.literal_eval(r["Aliases"]) if a and a.strip() and not pseudo(a)})
        except Exception:
            al = []
        cast.append({"canonical_name": main, "aliases": [a for a in al if a != main], "gender": gender(r["Gender"]),
                     "age": "unknown", "role": "", "prominence": (r.get("Category") or "").strip()})
    return cast


def resolver(cast):
    """PDNC name -> Main Name. 5% of quotes name the speaker by an alias ('Lucy' for 'Lucy Honeychurch')."""
    main = {m["canonical_name"].lower(): m["canonical_name"] for m in cast}
    alias = {}
    for m in cast:
        for a in m["aliases"]:
            alias.setdefault(a.lower(), set()).add(m["canonical_name"])

    def resolve(name):
        k = (name or "").strip().lower()
        if k in main:
            return main[k]
        hit = alias.get(k, set())
        return next(iter(hit)) if len(hit) == 1 else None
    return resolve


def index_row(pdnc, folder):
    authors = {}
    ap = os.path.join(pdnc, "PDNC-Author-Index.csv")
    if os.path.exists(ap):
        for r in csv.DictReader(open(ap, encoding="utf-8")):
            authors[r["Author Code"]] = f"{r.get('Given Name(s)', '')} {r.get('Surname(s)', '')}".strip()
    for r in csv.DictReader(open(os.path.join(pdnc, "PDNC-Novel-Index.csv"), encoding="utf-8")):
        if (r.get("Folder Name") or "").strip() == folder:
            return r, authors.get(r.get("Author Code"), "")
    return {}, ""


def prepare(pdnc, folder, budget):
    d = os.path.join(pdnc, "data", folder)
    raw = open(os.path.join(d, "novel_text.txt"), "rb").read()
    text = raw.decode("utf-8")
    if len(text) != len(raw):
        # PDNC spans are byte offsets and Java counts chars: only equal for an ASCII text (all 28 novels are).
        raise SystemExit(f"{folder}: the text is not pure ASCII; byte and char offsets would differ")
    text = unwrap(text)
    cast = load_cast(d)
    by_name = {m["canonical_name"]: m for m in cast}
    resolve = resolver(cast)

    chunks = pack(text, paragraphs(text), budget)
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8", newline="") as f:
        f.write(text)
    try:
        cut = split_chunks(f.name, chunks)
    finally:
        os.unlink(f.name)

    # one reference entry per sub-quotation
    entries, unresolved, untyped, placeholders = [], 0, 0, 0
    for r in csv.DictReader(open(os.path.join(d, "quotation_info.csv"), encoding="utf-8")):
        if pseudo(r["speaker"]):  # a group, or a speaker the annotators could not tell: no reference, not scored
            placeholders += 1
            continue
        who = resolve(r["speaker"])
        if who is None:
            unresolved += 1
            continue
        qt = (r["quoteType"] or "").strip().lower()
        if qt not in ("explicit", "anaphoric", "implicit"):
            qt, untyped = "untyped", untyped + 1
        try:
            to = [x for x in (resolve(a) for a in ast.literal_eval(r["addressees"])) if x]
        except Exception:
            to = []
        ref_exp = "" if r["referringExpression"] in ("nan", "") else r["referringExpression"]
        for a, b in ast.literal_eval(r["quoteByteSpans"]):
            entries.append({"line": text[a:b], "canonical_name": who, "emotion": "", "mood": "", "performance": "",
                            "start_offset": a, "end_offset": b, "quote_id": r["quoteID"], "quote_type": qt,
                            "addressees": to, "referring_expression": ref_exp})
        by_name[who]["quotes_in_book"] = by_name[who].get("quotes_in_book", 0) + 1
    entries.sort(key=lambda x: x["start_offset"])

    alias_re = {}
    for m in cast:
        forms = [f for f in [m["canonical_name"]] + m["aliases"] if len(f) > 2 and f.lower() not in PRONOUNS]
        if forms:
            alias_re[m["canonical_name"]] = re.compile(r"(?<!\w)(?:" + "|".join(re.escape(f) for f in sorted(
                forms, key=len, reverse=True)) + r")(?!\w)")

    ref_chunks, seg_chunks, seen = [], [], []
    stats = {"speech": 0, "speech_scored": 0, "sub_quotes": len(entries), "sub_quotes_on_speech": 0,
             "mixed_speaker_lines": 0}
    for ci, (a, e) in enumerate(chunks):
        body = text[a:e]
        starts, pos = [], a
        for ln in body.split("\n"):
            starts.append(pos)
            pos += len(ln) + 1
        ner = [dict(x) for x in entries if a <= x["start_offset"] < e]

        def line_of(off):
            k = 0
            for j, s in enumerate(starts):
                if s <= off:
                    k = j
            return k
        for x in ner:
            x["input_line"] = line_of(x["start_offset"])
        segs = [{"input_line": line_of(s), "kind": kind, "text": text[s:t], "start_offset": s, "end_offset": t}
                for kind, s, t in cut.get(ci, [])]
        for sg in segs:
            if sg["kind"] != "SPEECH":
                continue
            stats["speech"] += 1
            inside = [x for x in ner if x["start_offset"] < sg["end_offset"] and x["end_offset"] > sg["start_offset"]]
            stats["speech_scored"] += bool(inside)
            stats["mixed_speaker_lines"] += len({x["canonical_name"] for x in inside}) > 1
        for x in ner:
            stats["sub_quotes_on_speech"] += any(sg["kind"] == "SPEECH" and sg["start_offset"] < x["end_offset"]
                                                 and sg["end_offset"] > x["start_offset"] for sg in segs)
        here = []
        for n in [x["canonical_name"] for x in ner] + [t for x in ner for t in x["addressees"]]:
            if n not in here:
                here.append(n)
        for n, rx in alias_re.items():
            if n not in here and rx.search(body):
                here.append(n)
        roster = "\n".join(f"{n} | {by_name[n]['gender']} | {by_name[n]['age']}" for n in seen)
        seen += [n for n in here if n not in seen]
        ref_chunks.append({"index": ci, "block_id": ci, "start_offset": a, "end_offset": e,
                           "input_lines": body.split("\n"),
                           "previous_chunk": text[chunks[ci - 1][0]:chunks[ci - 1][1]] if ci else None,
                           "roster_before": roster,
                           "reference": {"cast_in_chunk": [by_name[n] for n in here], "scene_breakdown": [],
                                         "ner_block": ner}})
        seg_chunks.append({"index": ci, "segments": segs})

    row, author = index_row(pdnc, folder)
    person = str(row.get("Narrative Person", "")).split(".")[0]
    ref = {"_about": f"PDNC human annotation of '{row.get('Novel Title', folder)}' (CC-BY 4.0, Vishnubhotla, Hammond "
                     "and Hirst 2022), in the lab's reference layout. Speakers and quote types are human labels; "
                     "there is no scene, sound or delivery reference.",
           "book_profile": {"language": "en", "title": row.get("Novel Title", folder), "author": author,
                            "narration_pov": {"1": "first_person", "2": "second_person",
                                              "3": "third_person"}.get(person, "unknown"),
                            "genre": row.get("Genre", ""), "genre_confidence": 1.0, "genre_reasoning": "PDNC index"},
           "full_cast": cast, "chunks": ref_chunks}
    data = os.path.join(ROOT, "data")
    os.makedirs(data, exist_ok=True)
    json.dump(ref, open(os.path.join(data, f"reference_pdnc_{folder}{SUFFIX}.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)
    json.dump(seg_chunks, open(os.path.join(data, f"segments_pdnc_{folder}{SUFFIX}.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)
    print(f"{folder}: {len(chunks)} chunks, {len(cast)} characters; speech lines {stats['speech']}, with a PDNC "
          f"speaker {stats['speech_scored']} ({stats['mixed_speaker_lines']} cover two speakers); PDNC sub-quotations "
          f"{stats['sub_quotes']}, on a speech line {stats['sub_quotes_on_speech']}; quotes dropped for an unknown "
          f"speaker name {unresolved}, for a placeholder speaker (group / unknowable) {placeholders}; without a "
          f"type {untyped}")


if __name__ == "__main__":
    PDNC, WHICH = sys.argv[1], sys.argv[2]
    BUDGET = int(arg("--tokens", "2500"))
    SUFFIX = arg("--suffix", "")  # pdnc_<Novel><suffix>: keeps the data older gold labels are anchored to
    names = sorted(os.listdir(os.path.join(PDNC, "data"))) if WHICH == "all" else [WHICH]
    for name in names:
        prepare(PDNC, name, BUDGET)
