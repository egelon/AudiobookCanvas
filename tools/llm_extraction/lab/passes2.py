"""Passes beyond speakers: cast, delivery (emotion/mood/performance), scenes, sound cues, book profile."""
import json
import os
import re

from .common import chunk, segments, ref_for_segment, obj, render_lines, FULL_CAST, VOCAB, DATA, REF
from .passes import PASSES, reference_cast, cast_block, prev_block, fill

# ================================================================ PerformanceTags port (app/util/PerformanceTags)
MOODS = ["angry", "contemplative", "excited", "joyful", "mundane", "nervous", "sad", "stern", "surprised", "tender"]
EVENTS = ["pause", "sigh", "gasp", "laugh", "giggle", "sob", "scoff", "growl", "um", "gulp"]
_SP = r"[\s  -     　]"
_TAG = re.compile(_SP + r"*<([^<>]*)>")
_PUNCT0 = re.compile(r"^[.,;:!?…\"”’»)\]]")
_EMPH = re.compile(r"\(\(\((.*?)\)\)\)", re.S)
_DELIM = re.compile(r"\(\(\(|\)\)\)")
_WS = re.compile(_SP + "+")


def _ws(s):
    return _WS.sub(" ", s).strip(" ")


def _replace_tags(s, unknown):
    out, last = [], 0
    for m in _TAG.finditer(s):
        out.append(s[last:m.start()])
        last = m.end()
        if (m.group(1) in EVENTS) == unknown:
            out.append(m.group())
        else:
            out.append("" if last < len(s) and _PUNCT0.match(s[last]) else " ")
    out.append(s[last:])
    return "".join(out)


def _strip(markup):
    return _ws(_EMPH.sub(r"\1", _replace_tags(markup, False)))


def _balanced(s):
    open_ = False
    for m in _DELIM.finditer(s):
        is_open = m.group()[0] == "("
        if is_open == open_:
            return False
        open_ = is_open
    return not open_


def sanitize(performance, line):
    """None when the app would reject the markup (it must strip back to exactly the line)."""
    if performance is None or not _ws(performance):
        return None
    markup = _ws(_replace_tags(performance, True))
    if _ws(line) != _strip(markup) or not _balanced(markup):
        return None
    return markup


def normalize_mood(m):
    m = (m or "").strip().lower()
    return m if m in MOODS else None


def has_markup(p):
    return p is not None and ("(((" in p or any(f"<{e}>" in p for e in EVENTS))


# ================================================================ name matching (cast)
_TITLES = {"the", "a", "an", "of", "prince", "princess", "king", "queen", "lord", "lady", "sir", "elder", "captain",
           "unnamed", "mr", "mrs", "miss", "madame", "master", "archmage", "high", "general", "commander", "dame"}


def tokens(name):
    name = name.lower().replace("’", "'").replace("‘", "'")
    return {t for t in re.findall(r"[a-z']+", name) if t not in _TITLES}


def names_match(a_forms, b_forms):
    """True when any form of A equals or token-subsumes a form of B (e.g. 'Uther' ~ 'Sir Uther')."""
    for a in a_forms:
        for b in b_forms:
            if a.lower() == b.lower():
                return True
            ta, tb = tokens(a), tokens(b)
            if ta and tb and (ta <= tb or tb <= ta):
                return True
    return False


def ref_speaking(i):
    names = []
    for x in chunk(i)["reference"]["ner_block"]:
        n = x["canonical_name"]
        if n not in ("Narrator", "Unknown") and n not in names:
            names.append(n)
    return names


_PROD = json.load(open(os.path.join(DATA, "production_schema.json"), encoding="utf-8"))


# ---------------------------------------------------------------- cast
def cast_build(i, v, upstream=None):
    o = v.get("opts", {})
    c = chunk(i)
    roster = (upstream or {}).get("roster", c["roster_before"]) or "(empty - this is the first chunk)"
    cast_schema = json.loads(json.dumps(_PROD["properties"]["cast"]))
    if o.get("describe"):
        # one short who-is-this phrase per person (relations to others): for the speaker pass, not the app
        it = cast_schema["items"]
        props = {}
        for k, val in it["properties"].items():
            props[k] = val
            if k == "aliases":
                props["description"] = {"type": "string"}
        it["properties"], it["required"] = props, list(props)
    schema = obj({"cast": cast_schema})
    user = fill(v["user"], roster=roster, prev=prev_block(i, o.get("prev_lines", 0)),
                lines=render_lines(segments(i), max_narr_chars=o.get("max_narr_chars"),
                                   paragraphs=o.get("paragraphs", False)))
    return {"system": v["system"], "user": user, "schema": schema, "think": o.get("think", False),
            "max_tokens": o.get("max_tokens", 6000)}


def roster_names(i):
    return [ln.split(" | ")[0] for ln in chunk(i)["roster_before"].split("\n") if ln.strip()]


def snap_to_roster(cast, roster):
    """The app's CastReconciler matches names EXACTLY (case-insensitive), so 'Arthas Menethil' next to the
    roster's 'Prince Arthas Menethil' would mint a duplicate. Snap an entry to the ONE roster name it
    token-matches; keep the model's spelling as an alias. Ambiguous matches are left alone."""
    out = []
    for m in cast:
        m = dict(m, aliases=list(m.get("aliases", [])))
        forms = [m["canonical_name"]] + m["aliases"]
        # generic descriptors ('the orc', 'a guard') must never pull a new person into a roster entry
        proper = [f for f in forms if f.split()[:1] and f.split()[0].lower() not in ("the", "a", "an", "his", "her", "their")]
        if not any(f.lower() == r.lower() for f in forms for r in roster):
            hits = [r for r in roster if names_match(proper, [r])]
            if len(hits) == 1:
                if m["canonical_name"] not in m["aliases"]:
                    m["aliases"].append(m["canonical_name"])
                m["canonical_name"] = hits[0]
        out.append(m)
    return out


_CAST_DEFAULTS = {"aliases": [], "gender": "unknown", "age": "unknown", "role": "other", "prominence": "minor"}


def cast_decode(i, data, v, roster=None):
    """`roster` = the chain's roster names; default = the reference roster before chunk i."""
    data = {"cast": [dict(_CAST_DEFAULTS, **m) for m in data.get("cast", []) if m.get("canonical_name")]}
    if v.get("opts", {}).get("snap_roster"):
        return snap_to_roster(data["cast"], roster if roster is not None else roster_names(i))
    return data["cast"]


def cast_score(i, cast):
    c = chunk(i)
    errors = []
    forms = [[m["canonical_name"]] + m.get("aliases", []) for m in cast]
    speaking = ref_speaking(i)
    roster = roster_names(i)
    found = 0
    attr_ok = {"gender": 0, "age": 0}
    for n in speaking:
        ref = FULL_CAST.get(n, {"canonical_name": n, "aliases": []})
        hit = [k for k, f in enumerate(forms) if names_match(f, [n] + ref.get("aliases", []))]
        if hit:
            found += 1
            m = cast[hit[0]]
            for a in attr_ok:
                if m.get(a) == ref.get(a):
                    attr_ok[a] += 1
                else:
                    errors.append({"kind": f"{a} differs", "name": n, "got": m.get(a), "want": ref.get(a)})
        else:
            errors.append({"kind": "speaker missing", "name": n})
    roster = [ln.split(" | ")[0] for ln in c["roster_before"].split("\n") if ln.strip()]
    kept = sum(1 for n in roster if any(names_match(f, [n]) for f in forms))
    allref = [[k] + FULL_CAST[k].get("aliases", []) for k in FULL_CAST]
    extra = [m["canonical_name"] for m, f in zip(cast, forms) if not any(names_match(f, r) for r in allref)]
    for e in extra:
        errors.append({"kind": "not in gpt cast", "name": e})
    dup = len(cast) - len({m["canonical_name"].lower() for m in cast})
    # Entries the app would INSERT as new people although they are a roster person under another spelling.
    dup_risk = 0
    for m, f in zip(cast, forms):
        if any(x.lower() == r.lower() for x in f for r in roster):
            continue
        if any(names_match(f, [r]) for r in roster):
            dup_risk += 1
            errors.append({"kind": "would duplicate a roster person", "name": m["canonical_name"]})
    # What the speaker pass can choose from in the chain: roster before this chunk + this pass's cast.
    pool = forms + [[n] for n in roster]
    avail = sum(1 for n in speaking
                if any(names_match(f, [n] + FULL_CAST.get(n, {}).get("aliases", [])) for f in pool))
    return {"speaker_recall": round(found / len(speaking), 4) if speaking else 1.0,
            "speaker_available": round(avail / len(speaking), 4) if speaking else 1.0,
            "roster_kept": round(kept / len(roster), 4) if roster else 1.0,
            "gender_ok": round(attr_ok["gender"] / found, 4) if found else 0,
            "age_ok": round(attr_ok["age"] / found, 4) if found else 0,
            "extra": len(extra), "dupes": dup, "dup_risk": dup_risk, "cast_size": len(cast)}, errors


# ---------------------------------------------------------------- delivery (emotion / mood / performance)
def ref_speakers(i):
    """Teacher-forced speakers: the gpt-5.4 speaker of each speech segment (Narrator otherwise)."""
    out = []
    for s in segments(i):
        r = ref_for_segment(i, s)
        out.append(r["canonical_name"] if (r and s["kind"] == "SPEECH") else "Narrator")
    return out


def delivery_build(i, v, upstream=None):
    o = v.get("opts", {})
    segs = segments(i)
    speakers = (upstream or {}).get("speakers") or ref_speakers(i)
    targets = [k for k, s in enumerate(segs) if s["kind"] == "SPEECH" and speakers[k] != "Narrator"]
    moods = [m for m in MOODS if not (o.get("mundane_in_code") and m == "mundane")]
    props = {"emotion": {"type": "string"}, "mood": {"enum": moods + ([] if o.get("mundane_in_code") else [""])},
             "performance": {"type": "string"}}
    item = obj({k: props[k] for k in o.get("order", ["emotion", "mood", "performance"])})
    schema = obj({f"L{k}": item for k in targets})
    user = fill(v["user"], lines=render_lines(segs, labels=speakers, max_narr_chars=o.get("max_narr_chars")))
    return {"system": v["system"], "user": user, "schema": schema, "think": o.get("think", False),
            "max_tokens": o.get("max_tokens", 9000)}


def delivery_decode(i, data, v):
    segs = segments(i)
    out = {}
    for key, d in data.items():
        d = dict(d)
        d.setdefault("emotion", "")
        d.setdefault("mood", "")
        if v.get("opts", {}).get("mundane_in_code") and not d["emotion"].strip():
            d["mood"] = "mundane"  # neutral dialogue = empty emotion (the prompt's own rule)
        d.setdefault("performance", segs[int(key[1:])]["text"])  # not asked: the line itself (no markup)
        out[key] = d
    return out


def delivery_score(i, res):
    segs = segments(i)
    errors = []
    n = mood_ok = mood_n = valid = marked = emo = ref_marked = 0
    for key, d in res.items():
        k = int(key[1:])
        s = segs[k]
        ref = ref_for_segment(i, s)
        n += 1
        san = sanitize(d["performance"], s["text"])
        valid += san is not None or not d["performance"].strip()  # empty = "no markup", allowed
        marked += has_markup(san)
        emo += bool(d["emotion"].strip())
        if ref:
            mood_n += 1
            mood_ok += (d["mood"] or "") == (ref["mood"] or "")
            ref_marked += has_markup(ref["performance"])
        if san is None and d["performance"]:
            errors.append({"L": k, "kind": "performance rejected", "line": s["text"][:80], "perf": d["performance"][:100]})
    return {"mood_agree": round(mood_ok / mood_n, 4) if mood_n else None,
            "perf_valid": round(valid / n, 4) if n else None,
            "perf_marked": round(marked / n, 4) if n else None,
            "ref_perf_marked": round(ref_marked / mood_n, 4) if mood_n else None,
            "emotion_filled": round(emo / n, 4) if n else None,
            "mundane_rate": round(sum(1 for d in res.values() if d["mood"] == "mundane") / n, 4) if n else None, "n": n}, errors


# ---------------------------------------------------------------- scenes
def ref_open_scene(i):
    """Carry state the app would hand chunk i: the previous chunk's last scene when it runs into this chunk."""
    sc = chunk(i)["reference"]["scene_breakdown"]
    if i == 0 or not sc or not sc[0]["crosses_chunk_start"]:
        return None
    s = sc[0]
    return {"description": s["description"], "valence": s["valence"], "arousal": s["arousal"],
            "participants": s["participants"]}


def scenes_build(i, v, upstream=None):
    o = v.get("opts", {})
    up = upstream or {}
    segs = segments(i)
    speakers = up.get("speakers") or ref_speakers(i)
    cast = up.get("cast") or reference_cast(i)
    names = [m["canonical_name"] for m in cast]
    open_scene = up["open_scene"] if "open_scene" in up else ref_open_scene(i)
    props = {"why_new": {"enum": ["start of chunk", "new location", "time jump", "different people", "mood turn"]},
             "start_line": {"enum": list(range(len(segs)))}, "description": {"type": "string"},
             "valence": {"type": "number"}, "arousal": {"type": "number"},
             # no cast yet (a foreword): an empty enum is not a valid schema and llama.cpp refuses the request
             "participants": {"type": "array", "items": {"enum": names}} if names
             else {"type": "array", "items": {"type": "string"}, "maxItems": 0},
             "continues_open": {"type": "boolean"}, "open_at_end": {"type": "boolean"},
             "pov_character": {"enum": names + [""]}}
    if o.get("open_gate") and open_scene is None:
        del props["continues_open"]  # nothing was carried over: it cannot continue; False on decode
    if o.get("pov_gate") and up.get("pov", "third_person") == "third_person":
        del props["pov_character"]  # third-person book: no POV character exists; filled with "" on decode
        system = re.sub(r",? 'pov_character' \(.*?per scene or chapter\)", "", v["system"])
        system = system.replace("'open_at_end' (true ONLY on the LAST scene", "and 'open_at_end' (true ONLY on the LAST scene")
    else:
        system = v["system"]
    if o.get("open_gate") and open_scene is None:
        system = re.sub(r" 'continues_open' \(true ONLY on the FIRST scene.*?false otherwise\),", "", system)
    if not o.get("why_new"):
        del props["why_new"]
    scene = obj({k: props[k] for k in o.get("scene_order", list(props)) if k in props})
    arr = {"type": "array", "items": scene}
    if o.get("max_scenes"):
        arr["maxItems"] = o["max_scenes"]  # grammar-level cap: the model cannot emit more scenes
    schema = obj({"scenes": arr})
    carry = json.dumps({"open_scene": open_scene, "narration_pov": up.get("pov", "third_person")}, ensure_ascii=False)
    user = fill(v["user"], cast=cast_block(cast), carry=carry,
                lines=render_lines(segs, labels=speakers, max_narr_chars=o.get("max_narr_chars")))
    return {"system": system, "user": user, "schema": schema, "think": o.get("think", False),
            "max_tokens": o.get("max_tokens", 6000)}


_SCENE_DEFAULTS = {"description": "", "valence": 0.0, "arousal": 0.3, "participants": [], "open_at_end": False}


def scenes_decode(i, data, v):
    segs = segments(i)
    # items without a start line are unusable; other missing fields get defaults (lax providers)
    data = {"scenes": [dict(_SCENE_DEFAULTS, **s) for s in data.get("scenes", []) if "start_line" in s]
            or [dict(_SCENE_DEFAULTS, start_line=0)]}
    starts = [s["start_line"] for s in data["scenes"]]
    valid = bool(starts) and starts[0] == 0 and all(b > a for a, b in zip(starts, starts[1:]))
    out, seen = [], set()
    for s in sorted(data["scenes"], key=lambda s: s["start_line"]):
        if s["start_line"] in seen:
            continue
        seen.add(s["start_line"])
        out.append(dict(s))
    for s in out:
        s.setdefault("pov_character", "")
        s.setdefault("continues_open", False)
    if out:
        out[0]["start_line"] = 0
    if v.get("opts", {}).get("merge_single"):
        # The model marks a transition twice: the narration line where it happens (usually the tail of the
        # previous paragraph, i.e. the previous INPUT line) AND the next line. A one-line scene followed by
        # another scene is dropped: its line joins the scene before; the later start (the scene the model
        # described) is kept. At line 0 the next scene takes over line 0 instead.
        k = 0
        while k + 1 < len(out):
            if out[k + 1]["start_line"] - out[k]["start_line"] == 1:
                if k == 0:
                    out[1]["start_line"] = 0
                    out[1]["continues_open"] = bool(out[0].get("continues_open")) or bool(out[1].get("continues_open"))
                del out[k]
            else:
                k += 1
    mn = v.get("opts", {}).get("min_scene_lines")
    if mn:  # a scene shorter than mn lines is folded into the scene before it (the first into the next)
        changed = True
        while changed and len(out) > 1:
            changed = False
            for k in range(len(out)):
                end = out[k + 1]["start_line"] if k + 1 < len(out) else len(segs)
                if end - out[k]["start_line"] < mn:
                    if k == 0:
                        out[1]["start_line"] = 0
                    del out[k]
                    changed = True
                    break
    for k, s in enumerate(out):
        s["end_line"] = out[k + 1]["start_line"] - 1 if k + 1 < len(out) else len(segs) - 1
        s["start_input_line"] = segs[s["start_line"]]["input_line"]
        s["end_input_line"] = segs[s["end_line"]]["input_line"]
    return {"scenes": out, "starts_valid": valid}


def _per_line(scenes, a, b, field, n):
    arr = [None] * n
    for s in scenes:
        for L in range(s[a], s[b] + 1):
            if 0 <= L < n:
                arr[L] = s[field]
    return arr


def scenes_score(i, res):
    ref = chunk(i)["reference"]["scene_breakdown"]
    got = res["scenes"]
    rb = {s["aligned_start_line"] for s in ref[1:]}
    gb = {s["start_input_line"] for s in got[1:]}
    prec = sum(1 for b in gb if any(abs(b - r) <= 1 for r in rb)) / len(gb) if gb else (1.0 if not rb else 0.0)
    rec = sum(1 for r in rb if any(abs(b - r) <= 1 for b in gb)) / len(rb) if rb else 1.0
    f1_m2o = 2 * prec * rec / (prec + rec) if prec + rec else 0.0
    # Official F1: one-to-one matching (greedy by distance), so double-marking one transition is one hit
    # plus one false positive, not two hits.
    pairs = sorted((abs(b - r), b, r) for b in gb for r in rb if abs(b - r) <= 1)
    ub, ur, tp = set(), set(), 0
    for _, b, r in pairs:
        if b not in ub and r not in ur:
            ub.add(b); ur.add(r); tp += 1
    p1 = tp / len(gb) if gb else (1.0 if not rb else 0.0)
    r1 = tp / len(rb) if rb else 1.0
    f1 = 2 * p1 * r1 / (p1 + r1) if p1 + r1 else 0.0
    n = len(chunk(i)["input_lines"])
    dv = [abs(x - y) for x, y in zip(_per_line(got, "start_input_line", "end_input_line", "valence", n),
                                       _per_line(ref, "aligned_start_line", "aligned_end_line", "valence", n)) if x is not None and y is not None]
    da = [abs(x - y) for x, y in zip(_per_line(got, "start_input_line", "end_input_line", "arousal", n),
                                       _per_line(ref, "aligned_start_line", "aligned_end_line", "arousal", n)) if x is not None and y is not None]
    want_open = bool(ref and ref[0]["crosses_chunk_start"])
    want_end = bool(ref and ref[-1]["crosses_chunk_end"])
    pov_bad = sum(1 for s in got if s["pov_character"])
    errors = [{"kind": "pov set in third-person book", "n": pov_bad}] if pov_bad else []
    stray = sum(1 for s in got[1:] if s["continues_open"]) + sum(1 for s in got[:-1] if s["open_at_end"])
    return {"boundary_f1": round(f1, 4), "boundary_f1_m2o": round(f1_m2o, 4), "boundary_p": round(p1, 4),
            "boundary_r": round(r1, 4), "n_scenes": len(got), "n_ref": len(ref), "starts_valid": int(res["starts_valid"]),
            "valence_mae": round(sum(dv) / len(dv), 3) if dv else None,
            "arousal_mae": round(sum(da) / len(da), 3) if da else None,
            "continues_open_ok": int(bool(got) and got[0]["continues_open"] == want_open),
            "open_at_end_ok": int(bool(got) and got[-1]["open_at_end"] == want_end),
            "stray_flags": stray, "pov_ok": int(pov_bad == 0)}, errors


# ---------------------------------------------------------------- sound cues
def sound_build(i, v, upstream=None):
    o = v.get("opts", {})
    c = chunk(i)
    up = upstream or {}
    scenes = up.get("scenes") or [
        {"start_input_line": s.get("aligned_start_line", s["start_line"]),
         "end_input_line": s.get("aligned_end_line", s["end_line"]), "description": s["description"],
         "valence": s["valence"], "arousal": s["arousal"]} for s in c["reference"]["scene_breakdown"]]
    lines = c["input_lines"]
    parts = []
    for k, s in enumerate(scenes):
        text = "\n".join(lines[s["start_input_line"]:s["end_input_line"] + 1])
        mx = o.get("max_scene_chars")
        if mx and len(text) > mx:
            text = text[:mx * 2 // 3] + " [...] " + text[-(mx // 3):]
        parts.append(f"[scene_{k + 1}] {s['description']} (valence {s['valence']}, arousal {s['arousal']})\n{text}")
    cue = json.loads(json.dumps(_PROD["properties"]["scene_breakdown"]["items"]["properties"]["sound_cues"]))
    cue["items"]["properties"]["key"] = {"enum": VOCAB}
    if o.get("cue_order"):
        cue["items"] = obj({k: cue["items"]["properties"][k] for k in o["cue_order"]})
    if o.get("split_roles"):
        # beds and oneshots as two capped lists; a oneshot must recur (density >= 1) or the app never plays it
        props = cue["items"]["properties"]
        bed = obj({k: props[k] for k in ("key", "intensity", "prominence", "distance")})
        shot = obj({"key": props["key"], "intensity": props["intensity"], "prominence": props["prominence"],
                    "density_per_min": {"enum": [1, 2, 3, 4, 5, 6]}, "distance": props["distance"]})
        cue = obj({"beds": {"type": "array", "items": bed, "maxItems": 3},
                   "oneshots": {"type": "array", "items": shot, "maxItems": 3}})
        if o.get("place_mood"):
            # one REQUIRED place/weather bed, at most one more ambient bed, the mood as its own field ('none'
            # by default); the mood bed's level is set in code, below the place bed
            amb = [k for k in VOCAB if k not in MOOD_KEYS]
            if o.get("place_keys_only"):
                amb = [k for k in VOCAB if k in PLACE_KEYS]
            pbed = obj({"key": {"enum": amb}, "intensity": props["intensity"], "prominence": props["prominence"],
                        "distance": props["distance"]})
            ebed = pbed
            if o.get("extra_any"):  # the extra bed may be any non-mood key (livestock, sobbing, crowd...)
                ebed = dict(pbed, properties=dict(pbed["properties"], key={"enum": [k for k in VOCAB if k not in MOOD_KEYS]}))
            if o.get("layer_beds"):  # owner's layered model: the place itself + event-type beds layered on it
                pbed = dict(pbed, properties=dict(pbed["properties"], key={"enum": [k for k in VOCAB if k in SETTING_KEYS]}))
                lbed = dict(pbed, properties=dict(pbed["properties"], key={"enum": [k for k in VOCAB if k in LAYER_KEYS]}))
                cue = obj({"place_bed": pbed, "layer_beds": {"type": "array", "items": lbed, "maxItems": 2},
                           "mood": {"enum": sorted(MOOD_KEYS) + ["none"]},
                           "oneshots": {"type": "array", "items": shot, "maxItems": 3}})
            else:
              cue = obj({"place_bed": pbed, "extra_bed": {"type": "array", "items": ebed, "maxItems": 1},
                         "mood": {"enum": sorted(MOOD_KEYS) + ["none"]},
                         "oneshots": {"type": "array", "items": shot, "maxItems": 3}})
    schema = obj({f"scene_{k + 1}": cue for k in range(len(scenes))})
    genre = up.get("genre") or REF["book_profile"]["genre"]
    user = fill(v["user"], scenes="\n\n".join(parts), genre=genre, vocab=", ".join(VOCAB))
    return {"system": fill(v["system"], vocab=", ".join(VOCAB)), "user": user, "schema": schema,
            "think": o.get("think", False), "max_tokens": o.get("max_tokens", 6000)}


_CUE_DEFAULTS = {"intensity": 3, "prominence": 3, "distance": "near", "density_per_min": 1}


def sound_decode(i, data, v, n=None):
    """n = number of scenes asked (default: the teacher-forced reference scenes). A scene or field the
    provider left out (OpenRouter does not enforce 'required') becomes no cues / a default."""
    n = n if n is not None else max(len(chunk(i)["reference"]["scene_breakdown"]),
                                    max([int(k.split("_")[1]) for k in data if k.startswith("scene_")] or [0]))
    out = []
    for k in range(n):
        x = data.get(f"scene_{k + 1}", [])
        if isinstance(x, dict) and "place_bed" in x:  # place_mood -> beds/oneshots
            beds = [x["place_bed"]] + list(x.get("extra_bed", [])) + list(x.get("layer_beds", []))
            beds = [b for b in beds if isinstance(b, dict) and "key" in b]
            if x.get("mood") and x["mood"] != "none":
                top = max([b.get("prominence", 3) for b in beds] or [4])
                beds.append({"key": x["mood"], "intensity": 3, "prominence": max(1, min(4, top // 2)), "distance": "far"})
            x = {"beds": beds, "oneshots": x.get("oneshots", [])}
        if isinstance(x, dict):  # split_roles -> the production cue list
            cues = [dict(b, role="bed", density_per_min=0) for b in x.get("beds", []) if "key" in b]
            cues += [dict(o, role="oneshot") for o in x.get("oneshots", []) if "key" in o]
            x = [{f: c.get(f, _CUE_DEFAULTS.get(f)) for f in ("key", "role", "intensity", "prominence", "density_per_min", "distance")}
                 for c in cues]
        if v.get("opts", {}).get("clean_oneshots") and isinstance(x, list):
            # a mood is never a oneshot; one oneshot per key; one bed per key (place_bed == extra_bed)
            seen, kept, beds_seen = set(), [], set()
            for c in x:
                if c["role"] == "bed":
                    if c["key"] in beds_seen:
                        continue
                    beds_seen.add(c["key"])
                if c["role"] == "oneshot" and (c["key"] in MOOD_KEYS or c["key"] in seen):
                    continue
                if c["role"] == "oneshot":
                    seen.add(c["key"])
                kept.append(c)
            x = kept
        if v.get("opts", {}).get("mood_bed_cap") and isinstance(x, list):
            x = _cap_mood_beds(x)
        out.append(x)
    return out


# keys that can be the continuous ambience of a place (weather, water, landscape, room, crowd, machinery)
PLACE_KEYS = {"rain", "storm", "wind", "snowfall", "blizzard", "hail", "sandstorm", "fire", "forge", "wildfire", "ocean",
              "river", "waterfall", "dripping", "underwater", "rapids", "rain_on_window", "forest", "jungle", "meadow",
              "desert", "swamp", "cave", "mine", "garden", "mountain", "volcano", "ruins", "night_wildlife", "birdsong",
              "insects", "frogs", "cicadas", "crowd_murmur", "festive_crowd", "market", "battle_distant", "interior_room",
              "temple", "harbor", "encampment", "throne_room", "library", "dungeon_cell", "plaza", "arcane_hum",
              "machine_hum", "sailing_ship", "train", "airship"}
MOOD_KEYS = {"dread", "tension", "eerie", "wonder", "serene", "melancholy", "triumphant", "romance", "mystery", "hope"}
# event-type continuous sounds: their START is something the text narrates (weather breaks, a fire catches, a crowd
# erupts, a vehicle sets off, machinery or bells start). The layered beds of a scene; the timing pass asks where
# each is first described. The sound-timing pass also uses them as the only keys a bed may start late with.
LAYER_KEYS = {"rain", "storm", "wind", "snowfall", "blizzard", "hail", "sandstorm", "fire", "wildfire", "crowd_murmur",
              "festive_crowd", "commotion", "battle_distant", "siege", "swarm", "cart", "vehicle_engine", "train",
              "rowboat", "sailing_ship", "airship", "machine_hum", "gears", "arcane_hum", "portal", "reactor",
              "alarm", "siren", "bells", "pouring", "bubbling"}
# the place itself (room, landscape, water, wildlife, a hall): the scene's OVERALL bed, plays throughout
SETTING_KEYS = PLACE_KEYS - LAYER_KEYS


def _cap_mood_beds(cues, cap=4):
    """At most ONE mood bed per scene (the strongest), strictly quieter than the scene's strongest other bed,
    and at most `cap` (gpt-5.4's mood beds sit at ~2-4; the local model makes them the loudest bed). A place
    bed at prominence 1 is lifted to 2 so the mood bed can sit below it."""
    beds = [c for c in cues if c["role"] == "bed"]
    moods = [c for c in beds if c["key"] in MOOD_KEYS]
    keep = max(moods, key=lambda c: c["prominence"]) if moods else None
    place = [c for c in beds if c["key"] not in MOOD_KEYS]
    out = []
    for c in cues:
        if c["role"] == "bed" and c["key"] in MOOD_KEYS and c is not keep:
            continue
        if keep is not None and c["role"] == "bed" and c["key"] not in MOOD_KEYS and c["prominence"] < 2:
            c = dict(c, prominence=2)
        out.append(c)
    if keep is not None:
        top = max([max(2, c["prominence"]) for c in place] or [cap + 1])
        i = next(n for n, c in enumerate(out) if c is keep)
        out[i] = dict(keep, intensity=min(keep["intensity"], cap), prominence=max(1, min(keep["prominence"], cap, top - 1)))
    return out


def sound_score(i, res):
    ref = chunk(i)["reference"]["scene_breakdown"]
    errors = []
    jac, int_d, prom_d, counts = [], [], [], []
    role_ok = role_n = out_of_range = 0
    for k, cues in enumerate(res):
        rc = ref[k]["sound_cues"] if k < len(ref) else []
        gk, rk = {q["key"] for q in cues}, {q["key"] for q in rc}
        jac.append(len(gk & rk) / len(gk | rk) if gk | rk else 1.0)
        counts.append(len(cues))
        rmap = {q["key"]: q for q in rc}
        for q in cues:
            out_of_range += not (1 <= q["intensity"] <= 10 and 1 <= q["prominence"] <= 10)
            if q["key"] in rmap:
                role_n += 1
                role_ok += q["role"] == rmap[q["key"]]["role"]
                int_d.append(abs(q["intensity"] - rmap[q["key"]]["intensity"]))
                prom_d.append(abs(q["prominence"] - rmap[q["key"]]["prominence"]))
        errors.append({"scene": k + 1, "got": sorted(gk), "want": sorted(rk)})
    return {"key_jaccard": round(sum(jac) / len(jac), 4) if jac else None,
            "role_agree": round(role_ok / role_n, 4) if role_n else None,
            "intensity_mad": round(sum(int_d) / len(int_d), 2) if int_d else None,
            "prominence_mad": round(sum(prom_d) / len(prom_d), 2) if prom_d else None,
            "cues_per_scene": round(sum(counts) / len(counts), 2) if counts else 0,
            "out_of_range": out_of_range,
            # what the app can actually play: a oneshot at density 0 is never scheduled; > 4 beds are dropped (3 before 2026-12-03)
            "oneshot_silent": round(sum(1 for c in res for q in c if q["role"] == "oneshot" and q["density_per_min"] <= 0)
                                    / max(1, sum(1 for c in res for q in c if q["role"] == "oneshot")), 3),
            "scenes_over3_beds": sum(1 for c in res if sum(q["role"] == "bed" for q in c) > 3),
            "scenes_over4_beds": sum(1 for c in res if sum(q["role"] == "bed" for q in c) > 4),  # the app's cap since 2026-12-03
            "silent_scenes": sum(1 for c in res if not any(q["role"] == "bed" or q["density_per_min"] > 0 for q in c)),
            # mood-bed balance (gpt-5.4 on dev chunks: see ref_* in the same summary)
            **_mood_stats(res, ""), **_mood_stats([s["sound_cues"] for s in ref], "ref_")}, errors


def _mood_stats(scenes, prefix):
    n = max(1, len(scenes))
    def beds(c):
        return [q for q in c if q.get("role") == "bed"]
    with_mood = sum(1 for c in scenes if any(q["key"] in MOOD_KEYS for q in beds(c)))
    loudest = sum(1 for c in scenes if beds(c) and max(beds(c), key=lambda q: q["prominence"])["key"] in MOOD_KEYS)
    no_place = sum(1 for c in scenes if not any(q["key"] not in MOOD_KEYS for q in beds(c)))
    return {prefix + "mood_bed_share": round(with_mood / n, 3), prefix + "mood_loudest_share": round(loudest / n, 3),
            prefix + "no_place_bed_share": round(no_place / n, 3)}


# ---------------------------------------------------------------- book profile
def profile_build(i, v, upstream=None):
    o = v.get("opts", {})
    bp = REF["book_profile"]
    if upstream and "carry" in upstream:
        carry = upstream["carry"]
    else:
        carry = None if i == 0 else {"genre": bp["genre"], "genre_confidence": bp["genre_confidence"],
                                     "genre_reasoning": bp["genre_reasoning"], "narration_pov": bp["narration_pov"]}
    segs = segments(i)
    shown = segs[:o["first_lines"]] if o.get("first_lines") else segs
    schema = obj({"book_profile": _PROD["properties"]["book_profile"]})
    user = fill(v["user"], carry=json.dumps(carry, ensure_ascii=False) if carry else "(none - first chunk)",
                lines=render_lines(shown, max_narr_chars=o.get("max_narr_chars")))
    return {"system": v["system"], "user": user, "schema": schema, "think": o.get("think", False),
            "max_tokens": o.get("max_tokens", 3000)}


def profile_decode(i, data, v):
    p = dict(data.get("book_profile") or {})
    for k, d in (("language", ""), ("title", ""), ("author", ""), ("genre", ""), ("genre_confidence", 0.0),
                 ("genre_reasoning", ""), ("narration_pov", "unknown")):
        p.setdefault(k, d)
    return p


def profile_score(i, p):
    bp = REF["book_profile"]
    return {"pov_ok": int(p["narration_pov"] == bp["narration_pov"]), "lang_ok": int(p["language"] == bp["language"]),
            "title_ok": int(bool(tokens(p["title"]) & tokens(bp["title"]))),
            "author_ok": int(bool(tokens(p["author"]) & tokens(bp["author"]))),
            "genre_fantasy": int("fantasy" in p["genre"].lower())}, [{"got": p}]


PASSES.update({
    "cast": (cast_build, cast_decode, cast_score),
    "delivery": (delivery_build, delivery_decode, delivery_score),
    "scenes": (scenes_build, scenes_decode, scenes_score),
    "sound": (sound_build, sound_decode, sound_score),
    "profile": (profile_build, profile_decode, profile_score),
})
