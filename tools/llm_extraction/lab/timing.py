import collections
"""The sound-timing pass (7th pass): WHERE in the text each scene's sounds are heard.

Teacher-forced: the scenes and their chosen sound cues come from the reference (book 1: gpt-5.4's; a device book:
what the app stored). The chunk is shown as sentence units (lab/units.py), grouped under the scenes.

Modes (variant opts):
- anchor (default): one slot per chosen cue. 'shot_<key>' -> {"at": unit | none} (or, with opts.hits > 1, an
  array of up to `hits` units); 'bed_<key>' (non-mood beds) -> {"start": unit | scene_start, "end": unit | scene_end}.
- find (opts.find): the pass also lists sound events of its own, per scene, up to opts.find units with a key
  from the vocabulary (opts.find_keys: 'scene' = only the scene's cue keys, 'vocab' = any non-mood key).

Scored against data/gold_timing/<book>_c<i>.json (text events labelled by hand-checked subagents, LABELLING.md).
Times are estimated from characters (CHARS_PER_S, ~150 words a minute).
"""
import json, os

from .common import BOOK, DATA, chunk, load_json, obj, segments
from .passes import PASSES, fill
from .passes2 import LAYER_KEYS, MOOD_KEYS, PLACE_KEYS, SETTING_KEYS
from .common import VOCAB
from .units import units, SPACE

CHARS_PER_S = 15.0
SHOT_SENTINEL, START_SENTINEL, END_SENTINEL = "none", "scene_start", "scene_end"
NOT_DESCRIBED = "not_described"
# keys only (no words): weather layers, and settings with a roof over them
WEATHER_KEYS = {"rain", "storm", "wind", "snowfall", "blizzard", "hail", "sandstorm"}
INDOOR_KEYS = {"interior_room", "library", "temple", "throne_room", "dungeon_cell"}
# keys that can sound continuously: every place / weather / ambience key + continuous non-place sounds (a crowd in
# uproar, a ride, machinery). A new bed (one the picker did not choose) may only be one of these.
BED_CAPABLE = PLACE_KEYS | {"commotion", "cart", "vehicle_engine", "rowboat", "siege", "swarm", "radio_static", "reactor",
                            "portal", "clock_tick", "gears", "bubbling", "pouring"}
# a one-moment key whose CONTINUING form is another key (a crowd that keeps cheering is a festive crowd)
CONTINUOUS_OF = {"cheer": "festive_crowd", "applause": "festive_crowd", "battle_cry": "battle_distant",
                 "vehicle_pass": "vehicle_engine", "wind_gust": "wind", "thunder": "storm"}
# keys whose START is an event the text narrates (weather breaks, a fire catches, a crowd erupts, a vehicle sets off,
# machinery starts): the only keys a mid-scene bed may have. Terrain / time-of-day keys are settings, never onsets.
ONSET_KEYS = LAYER_KEYS  # lab.passes2: the event-type beds
PRECIP = {"rain", "storm", "snowfall", "blizzard", "hail", "rain_on_window"}


def _scenes(i, scenes=None):
    """The scenes the pass works on: the given ones (a chain's own: start_line / end_line / description / sound_cues),
    else the reference's (teacher forcing)."""
    return scenes if scenes is not None else chunk(i)["reference"]["scene_breakdown"]


def scene_spans(i, scenes=None):
    """[(start_line, end_line)] per scene, made disjoint: a scene runs until the next one starts."""
    sc = _scenes(i, scenes)
    starts = [s.get("aligned_start_line", s["start_line"]) for s in sc]
    out = []
    for k, s in enumerate(sc):
        end = starts[k + 1] - 1 if k + 1 < len(sc) else s.get("aligned_end_line", s["end_line"])
        out.append((starts[k], max(starts[k], end)))
    return out


def scene_units(i, scenes=None):
    """[[unit]] per scene; a unit belongs to the scene whose line range holds its input line."""
    us, spans = units(i), scene_spans(i, scenes)
    out = [[] for _ in spans]
    for u in us:
        for k, (a, b) in enumerate(spans):
            if a <= u["input_line"] <= b:
                out[k].append(u)
                break
    return out


def scene_cues(i, k, scenes=None):
    """(shot keys, bed keys) of scene k: one-shots, then non-mood beds; one slot per key."""
    shots, beds = [], []
    for c in _scenes(i, scenes)[k].get("sound_cues", []):
        key = c.get("key")
        if not key or key in MOOD_KEYS:
            continue
        if c.get("role") == "oneshot" and key not in shots:
            shots.append(key)
        elif c.get("role") == "bed" and key not in beds:
            beds.append(key)
    return shots, beds


def overall_bed(beds, setting_only=False):
    """The scene's OVERALL bed (plays through the whole scene, never asked about): its first setting-type bed (a place /
    terrain key, not an event-type ONSET_KEYS one), else its first bed; None when it has no bed."""
    first_setting = next((b for b in beds if b in PLACE_KEYS and b not in ONSET_KEYS), None)
    if setting_only:  # an event-type bed is never the overall bed, even when it is the scene's only bed
        return first_setting
    return first_setting or (beds[0] if beds else None)


def oracle_beds(i, k, sus):
    """EXPERIMENT ONLY (teacher forcing from gold): the keys of gold mid-scene bed onsets in scene k (more than 2 units
    past its opening), so the pass gets a ready bed slot for them and only has to place the start."""
    f0, ids = _idx(sus[k][0]["uid"]), {_idx(u["uid"]) for u in sus[k]}
    return list(dict.fromkeys(e["key"] for e in gold(i) if e["kind"] == "bed_start" and e.get("onset")
                              and _idx(e["unit"]) in ids and _idx(e["unit"]) - f0 > 2
                              and e["key"] in VOCAB and e["key"] not in MOOD_KEYS))


def timing_build(i, v, upstream=None):
    o = v.get("opts", {})
    scenes = (upstream or {}).get("scenes")
    sus = scene_units(i, scenes)
    sc = _scenes(i, scenes)
    parts, schema_props = [], {}
    non_mood = [k for k in VOCAB if k not in MOOD_KEYS]
    for k, us in enumerate(sus):
        if not us:
            continue
        shots, beds = scene_cues(i, k, scenes)
        later = []
        if o.get("oracle_onsets"):
            extra = [x for x in oracle_beds(i, k, sus) if x not in beds]
            if o.get("later_slot"):
                later = extra
            else:
                beds = beds + extra
        ids = [u["uid"] for u in us]
        if o.get("narration_only"):  # gold: no sound is ever narrated inside a speech unit (0 of 199 hits)
            ids = [u["uid"] for u in us if u["kind"] != "SPEECH"] or ids
        slots = {}
        for key in ([] if o.get("no_shot_slots") else shots):
            if o.get("hits", 1) > 1:
                slots[f"shot_{key}"] = obj({"at": {"type": "array", "items": {"enum": ids}, "maxItems": o["hits"]}})
            else:
                slots[f"shot_{key}"] = obj({"at": {"enum": [SHOT_SENTINEL] + ids}})
        for key in beds:
            if o.get("layered"):  # overall bed: no slot; every other bed: the first unit that describes it
                if key != overall_bed(beds, o.get("setting_overall")):
                    slots[f"bed_{key}"] = obj({"first": {"enum": ids + [NOT_DESCRIBED]},
                                               "end": {"enum": [END_SENTINEL] + ids}})
                continue
            slots[f"bed_{key}"] = obj({"start": {"enum": [START_SENTINEL] + ids}, "end": {"enum": [END_SENTINEL] + ids}})
        for key in later:  # a bed that begins partway: only WHERE it is first heard, no default to fall back on
            slots[f"later_{key}"] = obj({"first": {"enum": ids}})
        if o.get("new_bed"):  # a continuous sound that begins partway through the scene (rain -> wind)
            pool = BED_CAPABLE if o.get("new_bed_keys") == "bed_capable" else PLACE_KEYS
            props = {"key": {"enum": [x for x in VOCAB if x in pool and x not in beds]}, "start": {"enum": ids}}
            if o.get("new_bed_end"):
                props["end"] = {"enum": [END_SENTINEL] + ids}
            slots["new_bed"] = {"type": "array", "items": obj(props), "maxItems": o.get("new_bed_max", 1)}
        if o.get("find"):
            keys = sorted(set(shots + beds)) if o.get("find_keys") == "scene" else non_mood
            if o.get("find_keys") == "oneshot":  # one-moment sounds only: no place / weather / ambience keys
                keys = [x for x in non_mood if x not in PLACE_KEYS]
            if o.get("no_body_schema"):  # owner decision: characters' body / voice sounds are the voice engine's
                keys = [x for x in keys if x not in BODY_KEYS]
            ev_props = {"at": {"enum": ids}, "key": {"enum": keys}}
            if o.get("continues"):  # a sound that keeps going from this unit on becomes a bed layer there
                keys = [x for x in non_mood if (x not in PLACE_KEYS or x in BED_CAPABLE) and x not in beds
                        and not (o.get("no_body_schema") and x in BODY_KEYS)]
                ev_props = {"at": {"enum": ids}, "key": {"enum": keys}, "continues": {"type": "boolean"}}
            ev = obj(ev_props)
            slots[o.get("list_name", "more_sounds")] = {"type": "array", "items": ev, "maxItems": o["find"]}
        if not slots:
            continue
        names = ", ".join(n for n in slots if n not in (o.get("list_name", "more_sounds"), "new_bed")) or "(none chosen)"
        rows = "\n".join(f"{u['uid']} ({u['kind'].lower()}): {u['text']}" for u in us)
        head = f"[scene_{k + 1}]"
        if o.get("descriptions", True):
            head += f" {sc[k].get('description', '')}"
        if o.get("layered"):
            parts.append(f"{head}\noverall bed: {overall_bed(beds, o.get("setting_overall")) or '(none)'}\nother beds: {names}\n"
                         f"preferred one-shots: {', '.join(shots) or '(none)'}\n{rows}")
        elif o.get("no_shot_slots"):  # the chosen one-shots are only keys to prefer
            parts.append(f"{head}\nbeds: {names}\npreferred one-shots: {', '.join(shots) or '(none)'}\n{rows}")
        else:
            parts.append(f"{head}\nsounds: {names}\n{rows}")
        schema_props[f"scene_{k + 1}"] = obj(slots)
    schema = obj(schema_props)
    user = fill(v["user"], scenes="\n\n".join(parts))
    allowed = [x for x in non_mood if x not in PLACE_KEYS] if o.get("find_keys") == "oneshot" else non_mood
    if o.get("continues"):
        allowed = [x for x in non_mood if x not in PLACE_KEYS or x in BED_CAPABLE]
    if o.get("no_body_schema"):
        allowed = [x for x in allowed if x not in BODY_KEYS]
    return {"system": fill(v["system"], vocab=", ".join(allowed)), "user": user, "schema": schema,
            "think": o.get("think", False), "max_tokens": o.get("max_tokens", 3000)}


def _idx(uid):
    """'U017' -> 17; anything else (a sentinel, a malformed id) -> None."""
    return int(uid[1:]) if isinstance(uid, str) and uid.startswith("U") and uid[1:].isdigit() and uid[1:].isascii()         else None


def _o(v):
    """A reply field that should be an object: anything else counts as missing (the app's port does the same)."""
    return v if isinstance(v, dict) else {}


def _a(v):
    """A reply field that should be a list of objects: other items are skipped."""
    return [e for e in v if isinstance(e, dict)] if isinstance(v, list) else []


def timing_decode(i, data, v, n=None, scenes=None):
    """{'scene_k': {'hits': [(key, unit idx)], 'beds': {key: (start idx|None, end idx|None)}}}.
    Rules: a unit outside the scene or a missing slot -> sentinel; bed end <= start -> scene_end; a bed start in the
    scene's first unit -> scene_start; one hit per (key, unit); hits of a slot sorted."""
    o = v.get("opts", {})
    sus = scene_units(i, scenes)
    out = {}
    for k, us in enumerate(sus):
        if not us:
            continue
        ids = {_idx(u["uid"]) for u in us}
        first = min(ids)
        sk = _scenes(i, scenes)[k]
        # a scene that continues one open at the chunk start: its first unit here is not the scene's opening, so a
        # described unit is always an anchor (the opening rule would play it from the scene's real start)
        cont = bool(o.get("continued_anchor") and (sk.get("continues_open") or sk.get("crosses_chunk_start")))
        shots, beds = scene_cues(i, k, scenes)
        later = []
        if o.get("oracle_onsets"):
            extra = [y for y in oracle_beds(i, k, sus) if y not in beds]
            if o.get("later_slot"):
                later = extra
            else:
                beds = beds + extra
        x = _o(data.get(f"scene_{k + 1}"))
        hits, bed_out = [], {}
        for key in shots:
            at = _o(x.get(f"shot_{key}")).get("at")
            for a in (at if isinstance(at, list) else [at]):
                j = _idx(a)
                if j in ids and (key, j) not in hits:
                    hits.append((key, j))
        for key in beds:
            b = _o(x.get(f"bed_{key}"))
            if o.get("layered"):
                if key == overall_bed(beds, o.get("setting_overall")):
                    bed_out[key] = (None, None)
                    continue
                if o.get("drop_undescribed") and b.get("first") == NOT_DESCRIBED:  # no sentence describes it
                    continue
                j, e = _idx(b.get("first")), _idx(b.get("end"))
                s = j if j in ids and (cont or j - first > 2) else None  # described in the opening units -> whole scene
                e = e if e in ids and (s is None or e > s) else None
                if (o.get("indoor_weather") and s is None and key in WEATHER_KEYS
                        and overall_bed(beds, True) in INDOOR_KEYS):
                    continue  # weather under a roof plays only from the sentence that brings it in
                if o.get("layer_rules"):
                    if key in BODY_KEYS:  # a character's own sound is the voice engine's, never a bed
                        continue
                    if key not in ONSET_KEYS and key not in CONTINUOUS_OF:  # only event-type beds start late
                        s, e = None, None
                bed_out[key] = (s, e)
                continue
            s, e = _idx(b.get("start")), _idx(b.get("end"))
            s = s if s in ids and s != first else None
            e = e if e in ids else None
            if e is not None and s is not None and e <= s:
                e = None
            bed_out[key] = (s, e)
        for key in later:  # first heard within 2 units of the opening -> the whole scene
            j = _idx((x.get(f"later_{key}") or {}).get("first"))
            if j in ids:
                bed_out[key] = (None if j - first <= 2 else j, None)
        if o.get("layered") and o.get("layer_collide"):  # one first unit for beds of different kinds = a guess
            starts = collections.defaultdict(list)
            for key, (st, en) in bed_out.items():
                if st is not None:
                    starts[st].append(key)
            for st, keys in starts.items():
                if len(keys) > 1 and not all(_family(keys[0]) & _family(k2) or {keys[0], k2} <= PRECIP for k2 in keys[1:]):
                    for key in keys:
                        bed_out[key] = (None, None)
        for nb in _a(x.get("new_bed"))[:o.get("new_bed_max", 1)] if o.get("new_bed") else []:
            j, key, en = _idx(nb.get("start")), nb.get("key"), _idx(nb.get("end"))
            if isinstance(key, str) and key and j in ids and key not in bed_out:
                en = en if en in ids and en > j else None
                bed_out[key] = (j if cont or j != first else None, en)
        for ev in _a(x.get(o.get("list_name", "more_sounds"))) if o.get("find") else []:
            j, key = _idx(ev.get("at")), ev.get("key")
            if not isinstance(key, str):
                continue
            if o.get("drop_bed_dupes") and key in beds:  # the scene's bed already plays it throughout
                continue
            if o.get("continues") and ev.get("continues") is True and j in ids:
                bk = key if key in BED_CAPABLE else CONTINUOUS_OF.get(key)
                if o.get("onset_rules"):  # an onset key, past the scene's first unit, unlike every bed, 1 per scene
                    fam = lambda x: _family(x) | ({"precip"} if x in PRECIP else set())
                    if (bk not in ONSET_KEYS or j == first or any(fam(bk) & fam(b) for b in bed_out)
                            or len(bed_out) > len(beds)):
                        bk = None
                if bk and bk not in bed_out:
                    bed_out[bk] = (j if j != first else None, None)
            if o.get("continues") and key in PLACE_KEYS and o.get("place_never_hit"):  # a bed key is never a hit
                continue
            if j in ids and key and (key, j) not in hits:
                hits.append((key, j))
        if o.get("no_body"):  # characters' own body / voice sounds are left to the voice engine
            hits = [h for h in hits if h[0] not in BODY_KEYS]
        out[f"scene_{k + 1}"] = {"hits": sorted(hits, key=lambda h: h[1]), "beds": bed_out}
    if o.get("no_body"):
        out["_no_body"] = True
    return out


# A character's own body or voice sound (and gold events with no key: coughs, snorts). Owner question: the voice
# engines perform these from the delivery pass's tags, so the soundscape may leave them out.
BODY_KEYS = {"sigh", "gasp", "laughter", "sobbing", "breathing", "panting", "snoring", "whispers", "scream", "none"}


def gold(i, no_body=False):
    path = os.path.join(DATA, "gold_timing", f"{BOOK}_c{i}.json")
    if not os.path.exists(path):
        return None
    ev = load_json(path)["events"]
    return [e for e in ev if e["key"] not in BODY_KEYS] if no_body else ev


def _keys(ev):
    return {ev["key"]} | set(ev.get("alt_keys") or [])


# Lenient scoring only: keys a listener would take for the same sound event.
FAMILIES = [{"melee_hit", "impact", "shield_block", "metal_clang", "blade_draw", "armor_clank", "clatter"},
            {"crowd_murmur", "festive_crowd", "cheer", "applause", "commotion", "battle_cry", "laughter"},
            {"footsteps", "footsteps_run", "creature_footfall", "mount", "cart"},
            {"creature_roar", "creature_growl", "creature_screech", "beast_howl", "distant_howls"},
            {"breathing", "panting", "sigh", "gasp", "sobbing"}, {"fire", "forge", "wildfire", "sizzle"},
            {"wind", "wind_gust", "storm", "blizzard"}, {"magic_shimmer", "arcane_hum", "portal", "energy_zap", "teleport"},
            {"horse_whinny", "mount"}, {"door", "knock", "lock", "creaking"},
            {"cart", "vehicle_engine", "vehicle_pass", "train", "rowboat", "sailing_ship", "airship"},
            {"commotion", "crowd_murmur", "festive_crowd", "market", "plaza"}, {"rain", "rain_on_window", "storm", "thunder"}]


def _family(key):
    out = {key}
    for f in FAMILIES:
        if key in f:
            out |= f
    return out


def timing_score(i, res, scenes=None):
    g = gold(i, no_body=bool(res.get("_no_body")))
    if g is None:
        raise RuntimeError(f"no gold for {BOOK} chunk {i}")
    sus = scene_units(i, scenes)
    # character position (end of unit) inside its scene -> seconds
    pos, scene_len = {}, {}
    for k, us in enumerate(sus):
        t = 0
        for u in us:
            t += len(u["text"]) + 1
            pos[_idx(u["uid"])] = t / CHARS_PER_S
        scene_len[k] = t / CHARS_PER_S
    scene_of = {_idx(u["uid"]): k for k, us in enumerate(sus) for u in us}
    gh = [e for e in g if e["kind"] == "hit" and _idx(e["unit"]) in scene_of]
    ga = [e for e in g if e["kind"] in ("hit", "bed_start") and _idx(e["unit"]) in scene_of]
    m = {"onsets": 0, "onset_hit": 0, "new_beds": 0, "new_bed_ok": 0, "gold_explicit": 0, "found_explicit": 0, "fam_pm1": 0, "fam_found": 0, "pred_hits": 0, "hit_pm1": 0, "hit_exact": 0, "gold_hits": len(gh), "gold_reachable": 0, "found_reachable": 0,
         "found_any": 0, "shot_slots": 0, "shot_none": 0, "shot_gold_none": 0, "bed_slots": 0, "bed_start_ok": 0,
         "bed_end_ok": 0, "bed_onsets": 0, "bed_onset_found": 0}
    errs, base = [], []
    errors = []
    for k, us in enumerate(sus):
        r = res.get(f"scene_{k + 1}")
        if r is None:
            continue
        shots, beds = scene_cues(i, k, scenes)
        gk = [e for e in gh if scene_of[_idx(e["unit"])] == k]
        # precision of every predicted hit
        for key, j in r["hits"]:
            m["pred_hits"] += 1
            near = [e for e in gk if key in _keys(e) and abs(_idx(e["unit"]) - j) <= 1]
            m["hit_pm1"] += bool(near)
            m["hit_exact"] += any(_idx(e["unit"]) == j for e in near)
            fam = [e for e in ga if scene_of[_idx(e["unit"])] == k and _family(key) & _keys(e)
                   and abs(_idx(e["unit"]) - j) <= 1]
            m["fam_pm1"] += bool(fam)
            if not near:
                errors.append({"scene": k + 1, "false_hit": key, "unit": f"U{j:03d}", "family_ok": bool(fam)})
        # slots answered none, and whether the gold has the key at all
        for key in shots:
            m["shot_slots"] += 1
            m["shot_none"] += not any(h[0] == key for h in r["hits"])
            m["shot_gold_none"] += not any(key in _keys(e) for e in gk)
        # recall: gold hits whose key the scene chose (reachable) and any gold hit
        for e in gk:
            reach = any(s in _keys(e) for s in shots)
            got = [j for key, j in r["hits"] if key in _keys(e)]
            hit = any(abs(j - _idx(e["unit"])) <= 1 for j in got)
            m["gold_reachable"] += reach
            m["found_reachable"] += reach and hit
            m["found_any"] += hit
            ex = e.get("certainty") == "explicit"
            m["gold_explicit"] += ex
            m["found_explicit"] += ex and any(abs(j - _idx(e["unit"])) <= 1 for key, j in r["hits"] if _family(key) & _keys(e))
            m["fam_found"] += any(abs(j - _idx(e["unit"])) <= 1 for key, j in r["hits"] if _family(key) & _keys(e))
            if reach:
                L, p = scene_len[k], pos[_idx(e["unit"])]
                rand = (p * p + (L - p) ** 2) / (2 * L) if L else 0  # expected |error| of a uniform random time
                base.append(rand)
                errs.append(min(abs(pos[j] - p) for j in got) if got else rand)
                if not hit:
                    errors.append({"scene": k + 1, "missed": e["key"], "unit": e["unit"], "evidence": e.get("evidence")})
        # beds
        for key, (s, en) in r["beds"].items():
            if key not in beds:  # a new_bed answer: right when a gold bed of that family starts within +-2 units
                m["new_beds"] += 1
                m["new_bed_ok"] += s is not None and any(
                    e["kind"] == "bed_start" and _family(key) & _keys(e) and abs(_idx(e["unit"]) - s) <= 2 for e in g)
                continue
            m["bed_slots"] += 1
            on = [e for e in g if e["kind"] == "bed_start" and e.get("onset") and key in _keys(e)
                  and scene_of.get(_idx(e["unit"])) == k]
            off = [e for e in g if e["kind"] == "bed_end" and key in _keys(e) and scene_of.get(_idx(e["unit"])) == k]
            if on:
                m["bed_onsets"] += 1
                ok = s is not None and any(abs(s - _idx(e["unit"])) <= 1 for e in on)
                m["bed_onset_found"] += ok
                m["bed_start_ok"] += ok
            else:
                m["bed_start_ok"] += s is None
            m["bed_end_ok"] += (en is not None and any(abs(en - _idx(e["unit"])) <= 1 for e in off)) if off else en is None
        # any bed answer (chosen or new) starting within +-2 units of a gold onset of its family
        for e in g:
            f0 = _idx(sus[k][0]["uid"])  # 'scene_start' = the scene's first unit
            if (e["kind"] == "bed_start" and e.get("onset") and scene_of.get(_idx(e["unit"])) == k
                    and _idx(e["unit"]) - f0 > 2  # an onset at the scene's opening is a whole-scene bed: free
                    and _keys(e) - {"none"} - MOOD_KEYS):  # no sound key fits (music, drums): unreachable
                m["onsets"] += 1
                m["onset_hit"] += any(abs((f0 if st is None else st) - _idx(e["unit"])) <= 2 and _family(key) & _keys(e)
                                      for key, (st, _) in r["beds"].items())
    P = lambda a, b: round(a / b, 4) if b else None
    metrics = {"hit_precision": P(m["hit_pm1"], m["pred_hits"]), "hit_exact_precision": P(m["hit_exact"], m["pred_hits"]),
               "recall_reachable": P(m["found_reachable"], m["gold_reachable"]),
               "recall_all": P(m["found_any"], m["gold_hits"]),
               "precision_family": P(m["fam_pm1"], m["pred_hits"]), "recall_all_family": P(m["fam_found"], m["gold_hits"]),
               "recall_explicit_family": P(m["found_explicit"], m["gold_explicit"]),
               "ceiling": P(m["gold_reachable"], m["gold_hits"]),
               "hits_per_scene": round(m["pred_hits"] / max(1, len([s for s in sus if s])), 2),
               "none_share": P(m["shot_none"], m["shot_slots"]), "gold_none_share": P(m["shot_gold_none"], m["shot_slots"]),
               "bed_start_ok": P(m["bed_start_ok"], m["bed_slots"]), "bed_end_ok": P(m["bed_end_ok"], m["bed_slots"]),
               "onset_recall": P(m["onset_hit"], m["onsets"]),
               "new_bed_precision": P(m["new_bed_ok"], m["new_beds"]),
               "new_beds_per_scene": round(m["new_beds"] / max(1, len([s for s in sus if s])), 2),
               "bed_onset_found": P(m["bed_onset_found"], m["bed_onsets"]),
               "err_s_mean": round(sum(errs) / len(errs), 1) if errs else None,
               "random_err_s_mean": round(sum(base) / len(base), 1) if base else None,
               **{f"n_{k}": v for k, v in m.items()}}
    return metrics, errors


PASSES["timing"] = (timing_build, timing_decode, timing_score)


# ---- the pass's answer as the production sound_cues (chain.py; the app's ExtractionChain does the same) ----------

TIMED_ONESHOT_CAP = 6  # owner decision: up to 6 one-shot keys per scene, each played at its text moments
NEW_CUE = {"intensity": 5, "prominence": 5, "density_per_min": 0, "distance": "mid"}  # a sound pass 5 did not choose


def _new_cue(key, role):
    return {"key": key, "role": role, **NEW_CUE}


def unit_spans(i):
    """[(a, b)] per unit: its code-point span in the chunk text ("\n".join(input_lines)), whitespace trimmed.
    Segments are found in reading order as verbatim substrings (the app has the splitter's own positions)."""
    text = "\n".join(chunk(i)["input_lines"])
    seg_at, at = {}, 0
    out = []
    for u in units(i):
        si = u["segment"]
        if si not in seg_at:
            seg = segments(i)[si]["text"]
            pos = text.find(seg, at)
            if pos < 0:
                raise RuntimeError(f"chunk {i}: segment {si} not found in the chunk text")
            seg_at[si] = pos
            at = pos + len(seg)
        seg = segments(i)[si]["text"]
        a, b = u["char_start"], u["char_end"]
        while a < b and seg[a] in SPACE:
            a += 1
        while b > a and seg[b - 1] in SPACE:
            b -= 1
        out.append((seg_at[si] + a, seg_at[si] + b))
    return out


def unit_byte_spans(i):
    """unit_spans as UTF-8 byte offsets in the chunk text: the app adds the chunk's start offset in the book."""
    text = "\n".join(chunk(i)["input_lines"])
    pre = [0]
    for ch in text:
        pre.append(pre[-1] + len(ch.encode("utf-8")))
    return [(pre[a], pre[b]) for a, b in unit_spans(i)]


def timing_to_cues(i, scenes, res):
    """Each scene's sound_cues rewritten from the timing pass's decode (scenes = the assembled scene_breakdown):
    beds keep pass 5's order; a layered bed the decoder kept gets 'from' / 'until' (the UTF-8 byte span, in the
    chunk text, of its first / last unit) when it starts / stops inside the scene, one it dropped is removed, a new
    bed is added;
    one-shots = the timed keys first (each with 'at': the spans of its units; pass 5's own cue values when it
    chose that key), then pass 5's untimed one-shots with an EMPTY 'at' (the pass looked and found no moment: the
    app plays it sparsely; a cue with no 'at' at all was never asked), at most TIMED_ONESHOT_CAP keys, body sounds
    removed.
    A scene the pass did not answer keeps its cues."""
    spans = unit_byte_spans(i)
    for k, sc in enumerate(scenes):
        r = res.get(f"scene_{k + 1}")
        if r is None:
            continue
        cues = sc.get("sound_cues", [])
        _, slot_beds = scene_cues(i, k, scenes)
        beds_out = r["beds"]
        new = []
        for c in cues:
            if c.get("role") != "bed":
                continue
            key = c.get("key")
            if key in slot_beds and key not in beds_out:
                continue  # the decoder dropped it
            c = dict(c)
            st, en = beds_out.get(key, (None, None))
            if st is not None:
                c["from"] = list(spans[st])
            if en is not None:
                c["until"] = list(spans[en])
            new.append(c)
        have = {c.get("key") for c in new}
        for key, (st, en) in beds_out.items():
            if key not in have:
                c = _new_cue(key, "bed")
                if st is not None:
                    c["from"] = list(spans[st])
                if en is not None:
                    c["until"] = list(spans[en])
                new.append(c)
        chosen = {c.get("key"): c for c in cues if c.get("role") == "oneshot"}
        timed = {}
        for key, j in r["hits"]:
            if key in BODY_KEYS:
                continue
            timed.setdefault(key, []).append(list(spans[j]))
        shots = []
        for key, at in timed.items():
            shots.append(dict(chosen.get(key) or _new_cue(key, "oneshot"), at=at))
        for key, c in chosen.items():
            if key not in timed and key not in BODY_KEYS:
                shots.append(dict(c, at=[]))
        sc["sound_cues"] = new + shots[:TIMED_ONESHOT_CAP]
    return scenes
