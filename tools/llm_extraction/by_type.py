"""Speaker accuracy by quote type, pooled over a whole run (no model calls). For a human-labelled book:
LAB_BOOK=pdnc_<Novel> (see pdnc_prepare.py).

python -I by_type.py speakers <variant> [--chunks 0,1,2]   teacher-forced runs of run_pass.py
python -I by_type.py chain <tag> [--chunks ...]            chain.py runs (the model's own cast)
python -I by_type.py rules [--chunks ...]                  no model: the lab's explicit name-tag and
                                                           continuation rules, otherwise the speaker before
                                                           the last one (two people taking turns); also
                                                           prints how often each decode rule is right

Types (from PDNC): explicit = the narration names the speaker ('said Jane'); anaphoric = a pronoun or
description ('he said'); implicit = no tag. 'lines' counts the app's speech lines; 'quotes' counts PDNC
quotations (one quotation can be cut into several lines by its speech tag) and a quotation is right only
when every line of it is right. '>= 10 quotes' leaves out speakers with fewer than 10 quotations in the
whole book, the filter the PDNC papers report with.
"""
import glob, json, os, re, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, BOOK, REF, FULL_CAST, load_json, segments
from lab.passes import scored_lines, reference_cast, QUOTE_TYPES


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


MODE = sys.argv[1]
ALL = [c["index"] for c in REF["chunks"]]
CHUNKS = [int(x) for x in arg("--chunks", "").split(",") if x] or None


def rules(i):
    """The floor a model has to beat: name tags and continuations in code, everything else by turn-taking."""
    from lab.tags import resolve, continuations
    segs = segments(i)
    fixed = resolve(segs, reference_cast(i))
    cont = dict(continuations(segs))
    out, last, before = [], None, None
    for k, s in enumerate(segs):
        if s["kind"] != "SPEECH":
            out.append("Narrator")
            continue
        who = fixed.get(k) or (out[cont[k]] if k in cont else None) or before or "Unknown"
        out.append(who)
        if who != "Unknown" and who != last:
            last, before = who, last
    return out


def verdicts():
    """[(chunk, line dict, ok)] over every chunk x seed of the run."""
    out = []
    if MODE == "rules":
        for i in CHUNKS or ALL:
            got = rules(i)
            out += [(i, ln, got[ln["L"]] == ln["want"]) for ln in scored_lines(i)]
    elif MODE == "speakers":
        for p in sorted(glob.glob(os.path.join(RUNS, "speakers", sys.argv[2], "c*_s*.json"))):
            r = load_json(p)
            if "result" in r and (not CHUNKS or r["chunk"] in CHUNKS):
                out += [(r["chunk"], ln, r["result"][ln["L"]] == ln["want"]) for ln in scored_lines(r["chunk"])]
    elif MODE == "chain":
        for p in sorted(glob.glob(os.path.join(RUNS, "chain", sys.argv[2], "c*.json"))):
            if not re.fullmatch(r"c\d+\.json", os.path.basename(p)):
                continue
            r = load_json(p)
            if not CHUNKS or r["chunk"] in CHUNKS:
                wrong = {e["L"] for e in r["speaker_errors"]}  # chain.py's own verdict (names matched by alias)
                out += [(r["chunk"], ln, ln["L"] not in wrong) for ln in scored_lines(r["chunk"])]
    else:
        raise SystemExit(__doc__)
    return out


def table(rows):
    def cell(sel):
        lines = [ok for _, ln, ok in rows if sel(ln)]
        quotes = {}
        for c, ln, ok in rows:
            if sel(ln) and ln["quote_id"] is not None:
                key = (c, ln["quote_id"])
                quotes[key] = quotes.get(key, True) and ok
        q = list(quotes.values())
        return {"lines": f"{sum(lines)}/{len(lines)}", "line_acc": round(sum(lines) / len(lines), 4) if lines else None,
                "quotes": f"{sum(q)}/{len(q)}", "quote_acc": round(sum(q) / len(q), 4) if q else None}
    out = {"all": cell(lambda ln: True)}
    if any(ln["type"] for _, ln, _ in rows):
        for t in QUOTE_TYPES:
            out[t] = cell(lambda ln, t=t: ln["type"] == t)
        out["not explicit"] = cell(lambda ln: ln["type"] in ("anaphoric", "implicit"))
        big = {n for n, m in FULL_CAST.items() if m.get("quotes_in_book", 0) >= 10}
        out[">= 10 quotes"] = cell(lambda ln: ln["want"] in big)
    return out


def rule_checks():
    """How often the decode rules that overwrite the model's answer (lab/tags.py) agree with the reference."""
    from lab.tags import resolve, continuations, scare_quotes
    tag, same, new, scare = [0, 0], [0, 0], [0, 0], [0, 0]
    for i in CHUNKS or ALL:
        segs = segments(i)
        want = {ln["L"]: ln["want"] for ln in scored_lines(i)}
        for k, n in resolve(segs, reference_cast(i)).items():
            if k in want:
                tag[0] += n == want[k]
                tag[1] += 1
        for k, j in continuations(segs):
            if k in want and j in want:
                c = same if segs[k]["input_line"] == segs[j]["input_line"] else new
                c[0] += want[k] == want[j]
                c[1] += 1
        for k in scare_quotes(segs):
            scare[0] += want.get(k, "Narrator") == "Narrator"
            scare[1] += 1
    print(f"rules vs reference: name tag {tag[0]}/{tag[1]}; continuation inside one input line {same[0]}/{same[1]}, "
          f"across input lines {new[0]}/{new[1]}; scare quote not a reference speech line {scare[0]}/{scare[1]}")


rows = verdicts()
if not rows:
    raise SystemExit(f"no scored lines for {' '.join(sys.argv[1:])} in {RUNS}")
res = table(rows)
print(f"{BOOK}  {' '.join(sys.argv[1:])}  chunks {len({c for c, _, _ in rows})}")
print(f"{'':14s}{'lines':>12s}{'acc':>8s}{'quotes':>12s}{'acc':>8s}")
for name, c in res.items():
    print(f"{name:14s}{c['lines']:>12s}{c['line_acc'] if c['line_acc'] is not None else '-':>8}"
          f"{c['quotes']:>12s}{c['quote_acc'] if c['quote_acc'] is not None else '-':>8}")
if MODE == "rules":
    rule_checks()
if "--json" in sys.argv:
    print(json.dumps(res))
