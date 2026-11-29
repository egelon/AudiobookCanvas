"""Speaker accuracy by quote type, pooled over a whole run (no model calls). For a human-labelled book:
LAB_BOOK=pdnc_<Novel> (see pdnc_prepare.py).

python -I by_type.py speakers <variant> [--chunks 0,1,2]   teacher-forced runs of run_pass.py
python -I by_type.py chain <tag> [--chunks ...]            chain.py runs (the model's own cast)
python -I by_type.py rules [variant] [--chunks ...]        no model: what that speakers variant's decode
                                                           rules (default v20) do on their own, see below

Types (from PDNC): explicit = the narration names the speaker ('said Jane'); anaphoric = a pronoun or
description ('he said'); implicit = no tag. 'lines' counts the app's speech lines; 'quotes' counts PDNC
quotations (one quotation can be cut into several lines by its speech tag) and a quotation is right only
when every line of it is right. '>= 10 quotes' leaves out speakers with fewer than 10 quotations in the
whole book, the filter the PDNC papers report with.

`rules` prints three things for the variant's decode rules (lab/tags.py):
- the floor: name tags and continuations in code, every other line = the speaker before the last one;
- how often each rule that overwrites the model agrees with the reference;
- the ceiling: a perfect model's answers after the rules have overwritten them.
`--json` adds one machine-readable line.
"""
import glob, json, os, re, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import RUNS, ROOT, BOOK, REF, FULL_CAST, load_json, segments
from lab.passes import scored_lines, reference_cast, QUOTE_TYPES
from lab.tags import rules_for, scare_quotes


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


MODE = sys.argv[1]
NAME = sys.argv[2] if len(sys.argv) > 2 and not sys.argv[2].startswith("--") else None
ALL = [c["index"] for c in REF["chunks"]]
CHUNKS = [int(x) for x in arg("--chunks", "").split(",") if x] or None
OPTS = {}
if MODE == "rules":
    NAME = NAME or "v20"
    OPTS = load_json(os.path.join(ROOT, "variants", "speakers", NAME + ".json")).get("opts", {})


def rule_hits(i):
    """(name-tag hits {k: name}, continuation pairs [(k, j)], scare-quote lines) of the variant on chunk i."""
    segs = segments(i)
    resolve, continuations = rules_for(OPTS)
    fixed = resolve(segs, reference_cast(i)) if OPTS.get("override_tags") else {}
    cont = continuations(segs) if OPTS.get("continue_tags") else []
    return fixed, cont, (scare_quotes(segs) if OPTS.get("scare_quotes") else [])


def decode_rules(i, answers):
    """The variant's decode rules over a list of per-segment answers (what speakers_decode does after the model)."""
    fixed, cont, scare = rule_hits(i)
    out = [fixed.get(k, a) for k, a in enumerate(answers)]
    for k, j in cont:
        if out[j] != "Narrator" and k not in fixed:
            out[k] = out[j]
    for k in scare:
        out[k] = "Narrator"
    return out


def floor(i):
    """Name tags and continuations in code, everything else by turn-taking: the speaker before the last one."""
    segs = segments(i)
    fixed, cont, _ = rule_hits(i)
    cont = dict(cont)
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


def ceiling(i):
    want = {ln["L"]: ln["want"] for ln in scored_lines(i)}
    return decode_rules(i, [want.get(k, "Narrator" if s["kind"] != "SPEECH" else "Unknown")
                            for k, s in enumerate(segments(i))])


def verdicts(make=None):
    """[(chunk, line dict, ok)] over every chunk x seed of the run (or over `make(chunk)`'s answers)."""
    out = []
    if make:
        for i in CHUNKS or ALL:
            got = make(i)
            out += [(i, ln, got[ln["L"]] == ln["want"]) for ln in scored_lines(i)]
    elif MODE == "speakers":
        for p in sorted(glob.glob(os.path.join(RUNS, "speakers", NAME, "c*_s*.json"))):
            r = load_json(p)
            if "result" in r and (not CHUNKS or r["chunk"] in CHUNKS):
                out += [(r["chunk"], ln, r["result"][ln["L"]] == ln["want"]) for ln in scored_lines(r["chunk"])]
    elif MODE == "chain":
        for p in sorted(glob.glob(os.path.join(RUNS, "chain", NAME, "c*.json"))):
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


def show(title, res):
    print(title)
    print(f"{'':14s}{'lines':>12s}{'acc':>8s}{'quotes':>12s}{'acc':>8s}")
    for name, c in res.items():
        print(f"{name:14s}{c['lines']:>12s}{c['line_acc'] if c['line_acc'] is not None else '-':>8}"
              f"{c['quotes']:>12s}{c['quote_acc'] if c['quote_acc'] is not None else '-':>8}")


def rule_checks():
    """{rule: [agrees with the reference, fired]} for the rules that overwrite the model's answer."""
    tag, cont, scare = [0, 0], [0, 0], [0, 0]
    for i in CHUNKS or ALL:
        want = {ln["L"]: ln["want"] for ln in scored_lines(i)}
        fixed, pairs, sq = rule_hits(i)
        for k, n in fixed.items():
            if k in want:
                tag[0] += n == want[k]
                tag[1] += 1
        for k, j in pairs:
            if k in want and j in want:
                cont[0] += want[k] == want[j]
                cont[1] += 1
        for k in sq:
            scare[0] += k not in want  # right when the reference has no speaker for the line
            scare[1] += 1
    return {"name_tag": tag, "continuation": cont, "scare_quote": scare}


head = f"{BOOK}  {MODE} {NAME or ''}"
if MODE == "rules":
    out = {"floor": table(verdicts(floor)), "ceiling": table(verdicts(ceiling)), "rules": rule_checks()}
    show(f"{head}  floor (rules + turn-taking)", out["floor"])
    r = out["rules"]
    print(f"rules vs reference: name tag {r['name_tag'][0]}/{r['name_tag'][1]}; continuation "
          f"{r['continuation'][0]}/{r['continuation'][1]}; scare quote on a line the reference does not give a "
          f"speaker {r['scare_quote'][0]}/{r['scare_quote'][1]}")
    show(f"{head}  ceiling (a perfect model after the rules)", out["ceiling"])
else:
    rows = verdicts()
    if not rows:
        raise SystemExit(f"no scored lines for {' '.join(sys.argv[1:])} in {RUNS}")
    out = table(rows)
    show(f"{head}  chunks {len({c for c, _, _ in rows})}", out)
if "--json" in sys.argv:
    print(json.dumps(out))
