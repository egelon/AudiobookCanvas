"""End-to-end chain: every pass gets its upstream from the PREVIOUS passes' own output (no teacher forcing),
chunk after chunk, carrying roster / open scene / genre like ProcessTextFileViewModel does. Assembles the
exact production JSON (book_profile, cast, scene_breakdown, ner_block) per chunk.

python -I chain.py <config.json> [--chunks 0,1,2,...] [--seed 1] [--tag name] [--until speakers]
--until speakers stops each chunk after the speaker pass (profile, cast, speakers only): for a book whose
reference has speakers only (PDNC), half the model calls. --until sound skips only the delivery pass (upstream for
the sound-timing pass on a book with no scene reference).
config = {"profile": "v1", "cast": "v3", "speakers": "v8", "scenes": "v3", "sound": "v1", "delivery": "v1"}
(+ "timing": "<variant>" runs pass 7 after the assembly, on the scene_breakdown the app stores: each scene's
sound_cues become the timed list, see lab/timing.py timing_to_cues; a failed timing pass leaves them untimed)
Writes runs/chain/<tag>/c<chunk>.json (assembled production JSON + per-pass stats) and summary.json.
"""
import json, os, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.common import (RUNS, ROOT, call, load_json, save_json, chunk, segments, ref_for_segment, FULL_CAST,
                        corrections)
from lab.passes import PASSES
import lab.passes2 as P2
import lab.timing as T  # registers the sound-timing pass (pass 7)


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


CFG = load_json(sys.argv[1])
CHUNKS = [int(x) for x in arg("--chunks", "0,1,2,3,4,5,6,7,8,9").split(",")]
SEED = int(arg("--seed", "1"))
TAG = arg("--tag", os.path.splitext(os.path.basename(sys.argv[1]))[0] + f"_s{SEED}")
UNTIL = arg("--until", "delivery")
OUT = os.path.join(RUNS, "chain", TAG)
V = {p: load_json(os.path.join(ROOT, "variants", p, CFG[p] + ".json")) for p in
     ("profile", "cast", "speakers", "scenes", "sound", "delivery", "timing") if p in CFG}


# LAB_RECORD=<dir>: write every request as the phone spike's replay file (LlmSpikeActivity `--es run replay`),
# with the PC's reply, so the phone can answer the chain's REAL requests (built from real upstream output).
# The files quote the book: <dir> belongs under runs/ (gitignored).
RECORD = os.environ.get("LAB_RECORD")
_record_n = {}
if RECORD:
    os.makedirs(RECORD, exist_ok=True)


def run(pass_name, i, upstream, stats):
    build, decode, _ = PASSES[pass_name]
    v = V[pass_name]
    req = build(i, v, upstream)
    for attempt, seed in enumerate((SEED, SEED + 100)):  # one retry with another seed (e.g. a runaway hit max_tokens)
        data, info, raw = call(req["system"], req["user"], req["schema"], seed, think=req["think"],
                               max_tokens=req["max_tokens"], name=pass_name, mode=v.get("opts", {}).get("mode", "raw"))
        info["attempt"] = attempt
        if data is not None:
            break
    stats[pass_name] = info
    if RECORD:  # the phone spike's replay format: this exact request, with the PC's reply
        _record_n[i] = _record_n.get(i, 0) + 1
        label = f"c{i:03d}_{_record_n[i]:02d}{pass_name}"
        save_json(os.path.join(RECORD, label + ".json"), {
            "label": label, "pass": pass_name, "variant": CFG[pass_name], "chunk": i, "seed": seed,
            "system": req["system"], "user": req["user"], "schema": req["schema"], "max_tokens": req["max_tokens"],
            "pc_reply": (raw or {}).get("content"), "pc_info": info,
            "upstream": upstream if pass_name == "timing" else None})
    if data is None:
        raise RuntimeError(f"chunk {i} pass {pass_name}: no JSON (stop={info['stop']}) {info.get('error', '')[:400]}")
    return data


PRONOUNS = {"i", "me", "you", "he", "him", "his", "she", "her", "hers", "it", "we", "us", "they", "them"}
TITLES = {"the", "a", "an", "of", "prince", "princess", "king", "queen", "lord", "lady", "sir", "elder", "captain",
          "mr", "mrs", "miss", "master", "archmage", "high", "general", "lieutenant", "admiral", "commander", "dame",
          "unnamed"}


def _name_toks(f):
    return {t.lower().strip("'’") for t in f.replace(",", " ").split()} - TITLES


def _proper(f):
    w = f.split()
    caps = [t for t in w if t[:1].isupper()]
    return len(caps) >= 2 and len(caps) == len(w) and w[0].lower() != "the"


def clean_aliases(m, others, level=1):
    """roster_hygiene: drop aliases that are pronouns, or that are another person's canonical name or a full
    proper name (2+ capitalised words, not 'The ...') AND share no name word with this person's canonical
    name (Arthas aliased 'Varian Wrynn', Jaina 'Taretha Foxton'; 'Jaina Proudmoore' on 'Jaina' is kept).
    Such aliases merge different people and become speaker labels ('she').
    level 2 also drops a one-word capitalised alias that is a name word of another person and not of this
    one ('Varian' on Arthas when 'King Varian Wrynn' is in the roster). In the merge (level 2), a full proper
    name linked to an unrelated person only through an alias is inserted as its own person, and what a
    merge adds is cleaned against the person it is merged into."""
    own = _name_toks(m["canonical_name"])
    taken = {o.lower() for o in others}
    # ...only for a person with a name of their own: an 'Unnamed boy' aliased 'Arthas' IS identified by it
    named = any(t[:1].isupper() and t.lower() not in TITLES for t in m["canonical_name"].split())
    other_toks = set().union(*[_name_toks(o) for o in others]) - own if level >= 2 and named else set()
    keep = []
    for a in m.get("aliases", []):
        if not a or a.lower() in PRONOUNS:
            continue
        if (_proper(a) or a.lower() in taken) and not (_name_toks(a) & own):
            continue
        if len(a.split()) == 1 and a[:1].isupper() and a.lower().strip("'’") in other_toks:
            continue
        keep.append(a)
    return dict(m, aliases=keep)


def merge_roster(roster, cast):
    """CastReconciler-lite: exact case-insensitive match on canonical/aliases updates, else inserts."""
    level = int(CFG.get("roster_hygiene") or 0)
    if level:
        names = [c["canonical_name"] for c in cast] + list(roster)
        cast = [clean_aliases(m, [n for n in names if n != m["canonical_name"]], level) for m in cast]
    for m in cast:
        forms = {m["canonical_name"].lower()} | {a.lower() for a in m.get("aliases", [])}
        hit = next((k for k, r in roster.items() if k.lower() in forms
                    or forms & {a.lower() for a in r.get("aliases", [])}), None)
        if (hit is not None and level >= 2 and _proper(m["canonical_name"]) and hit.lower() not in forms
                and not (_name_toks(m["canonical_name"]) & _name_toks(hit))):
            hit = None  # level 2: a full proper name linked to an unrelated person only by an alias is someone else
        if hit is None:
            roster[m["canonical_name"]] = dict(m)
        else:
            r = roster[hit]
            r["aliases"] = sorted(set(r.get("aliases", [])) | set(m.get("aliases", [])) | {m["canonical_name"]} - {hit})
            if level >= 2:  # what the merge adds is checked against the person it is merged INTO
                r["aliases"] = clean_aliases(dict(r, canonical_name=hit), [n for n in roster if n != hit], level)["aliases"]
            if r.get("gender") in (None, "unknown") and m.get("gender") != "unknown":
                r["gender"] = m["gender"]
            if m.get("age") not in (None, "unknown"):
                r["age"] = m["age"]
    return roster


def assemble(i, profile, cast, speakers, scenes, delivery):
    segs = segments(i)
    ner = []
    for k, s in enumerate(segs):
        who = speakers[k]
        d = delivery.get(f"L{k}") if who not in ("Narrator",) else None
        ner.append({"line": s["text"], "character": who, "surface_form": who, "canonical_name": who,
                    "is_new_entity": False, "confidence": 1.0,
                    "emotion": (d or {}).get("emotion", "") if d else "", "mood": (d or {}).get("mood", "") if d else "",
                    "performance": (d or {}).get("performance", "") if d else ""})
    sb, last_line = [], -1
    for k, sc in enumerate(scenes):
        a, b = sc["start_input_line"], sc["end_input_line"]
        if a <= last_line:  # two scenes starting inside one input line: the app maps by input line
            if sb:
                sb[-1]["end_line"] = max(sb[-1]["end_line"], b)
            continue
        sb.append({"start_line": a, "end_line": b, "valence": sc["valence"], "arousal": sc["arousal"],
                   "description": sc["description"], "participants": sc.get("participants", []),
                   "continues_open": bool(sc.get("continues_open")) and k == 0, "open_at_end": bool(sc.get("open_at_end")),
                   "pov_character": sc.get("pov_character", ""), "sound_cues": sc.get("sound_cues", [])})
        last_line = b
    for k, s in enumerate(sb):  # contiguous cover of the input lines
        s["end_line"] = sb[k + 1]["start_line"] - 1 if k + 1 < len(sb) else len(chunk(i)["input_lines"]) - 1
    return {"book_profile": profile, "cast": cast, "scene_breakdown": sb, "ner_block": ner}


def score(i, speakers, roster):
    """Speaker accuracy vs the reference with name mapping through each chain person's forms."""
    forms = {n: [n] + r.get("aliases", []) for n, r in roster.items()}
    right = total = 0
    errs = []
    corr = corrections().get(str(i), {})
    for k, s in enumerate(segments(i)):
        if s["kind"] != "SPEECH":
            continue
        ref = ref_for_segment(i, s)
        if ref is None:
            continue
        want = corr.get(str(k), ref["canonical_name"])
        got = speakers[k]
        total += 1
        if got in ("Narrator", "Unknown") or want in ("Narrator", "Unknown"):
            ok = got == want
        else:
            ok = P2.names_match(forms.get(got, [got]), [want] + FULL_CAST.get(want, {}).get("aliases", []))
        right += ok
        if not ok:
            errs.append({"L": k, "text": s["text"][:80], "got": got, "want": want})
    return right, total, errs


state = {"roster": {}, "open_scene": None, "carry": None}
summary = {"config": CFG, "seed": SEED, "chunks": {}}
for i in CHUNKS:
    t0 = time.time()
    stats = {}
    up = {"carry": state["carry"]} if i else {"carry": None}
    profile = PASSES["profile"][1](i, run("profile", i, up, stats), V["profile"])
    roster_txt = "\n".join(f"{n} | {r.get('gender', 'unknown')} | {r.get('age', 'unknown')}" for n, r in state["roster"].items())
    cdata = run("cast", i, {"roster": roster_txt}, stats)
    cast = P2.cast_decode(i, cdata, V["cast"], roster=list(state["roster"]))
    merge_roster(state["roster"], cast)
    people = [dict(r, canonical_name=n) for n, r in state["roster"].items()]
    sdata = run("speakers", i, {"cast": people}, stats)
    speakers = PASSES["speakers"][1](i, sdata, V["speakers"], cast=people)
    pov = profile.get("narration_pov", "third_person")
    scenes, delivery = [], {}
    if UNTIL != "speakers":
        scd = run("scenes", i, {"speakers": speakers, "cast": people, "open_scene": state["open_scene"], "pov": pov}, stats)
        scenes = PASSES["scenes"][1](i, scd, V["scenes"])["scenes"]
        snd = run("sound", i, {"scenes": scenes, "genre": profile.get("genre", "")}, stats)
        for sc, cues in zip(scenes, PASSES["sound"][1](i, snd, V["sound"], n=len(scenes))):
            sc["sound_cues"] = cues
        if UNTIL != "sound":
            dd = run("delivery", i, {"speakers": speakers}, stats)
            delivery = PASSES["delivery"][1](i, dd, V["delivery"])
    out = assemble(i, profile, cast, speakers, scenes, delivery)
    timing = None
    if "timing" in V and UNTIL not in ("speakers", "sound") and out["scene_breakdown"]:
        # pass 7: when each sound is heard, on the scenes the app stores. A failed pass leaves the cues untimed.
        sb = out["scene_breakdown"]
        try:
            td = run("timing", i, {"scenes": sb}, stats)
            timing = T.timing_decode(i, td, V["timing"], scenes=sb)
            T.timing_to_cues(i, sb, timing)
        except Exception as e:  # noqa: BLE001 - the app's port also leaves the chunk untimed on any failure
            stats.setdefault("timing", {})["failed"] = f"{type(e).__name__}: {e}"[:300]
    last = out["scene_breakdown"][-1] if out["scene_breakdown"] else None
    state["open_scene"] = ({k: last[k] for k in ("description", "valence", "arousal", "participants")}
                           if last and last["open_at_end"] else None)
    state["carry"] = {k: profile.get(k) for k in ("genre", "genre_confidence", "genre_reasoning", "narration_pov")}
    right, total, errs = score(i, speakers, state["roster"])
    rec = {"chunk": i, "extraction": out, "stats": stats, "speaker_right": right, "speaker_total": total,
           "speaker_errors": errs, "roster_size": len(state["roster"]), "wall_s": round(time.time() - t0, 1)}
    if timing is not None:
        rec["timing"] = timing
        if T.gold(i) is not None:  # scored on the chain's own scenes
            rec["timing_metrics"] = T.timing_score(i, timing, scenes=out["scene_breakdown"])[0]
    save_json(os.path.join(OUT, f"c{i}.json"), rec)
    summary["chunks"][str(i)] = {"speaker_acc": round(right / total, 4) if total else None,
                                 "prompt_tok": sum(s["prompt_tok"] or 0 for s in stats.values()),
                                 "out_tok": sum(s["out_tok"] or 0 for s in stats.values()),
                                 "scenes": len(out["scene_breakdown"]), "cast": len(cast),
                                 "roster": len(state["roster"]), "wall_s": rec["wall_s"]}
    print(i, json.dumps(summary["chunks"][str(i)]), flush=True)
save_json(os.path.join(OUT, "roster.json"), state["roster"])
save_json(os.path.join(OUT, "summary.json"), summary)
