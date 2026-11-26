"""Multi-pass extraction on LM Studio: 1 cast -> 2 speakers -> 3 scenes -> 4 soundscape.

Reuses the production prompt's own wording (cut from request.json, which the app's
GptApiRepository.buildExtractChunkRequest produced) wherever a pass covers the same ground.
Input lines + speech/narration kind + paragraph come from the debug DialogueSplitter (segments.json).

Usage: python -I multipass.py <dir> [--seeds 42,43,44] [--think 2,3] [--tag name]
Not covered (no pass asks for them): book_profile, and per-line emotion / mood / performance.
"""
import json, os, sys, time, urllib.request

URL = "http://192.168.100.240:1234/api/v0/chat/completions"
MODEL = "gemma-4-e4b-it-qat"


def arg(name, default):
    return sys.argv[sys.argv.index(name) + 1] if name in sys.argv else default


D = sys.argv[1]
SEEDS = [int(s) for s in arg("--seeds", "42").split(",")]
THINK = {int(p) for p in arg("--think", "").split(",") if p}
TAG = arg("--tag", "mp")

prod = json.load(open(os.path.join(D, "request.json"), encoding="utf-8"))
SYS = prod["messages"][0]["content"]
PROD_SCHEMA = prod["response_format"]["json_schema"]["schema"]
SEGS = json.load(open(os.path.join(D, "segments.json"), encoding="utf-8"))
GOLD = json.load(open(os.path.join(D, "gold_en.json"), encoding="utf-8"))
N = len(SEGS)
SPEECH = [i for i, s in enumerate(SEGS) if s["kind"] == "SPEECH"]


def between(text, start, end):
    a = text.index(start) + len(start)
    return text[a:text.index(end, a)] if end else text[a:]


# ---- production wording, cut out so the passes cannot drift from it -------------------------
P_CAST = between(SYS, "[cast] ", "\n")
P_SCENE_RULES = between(SYS, "that together cover every input line. ", " Number the current-chunk lines")
P_SCENE_FIELDS = between(SYS, "start_line == end_line), ", " and 'sound_cues'.")
P_CUES = between(SYS, "and 'sound_cues'. ", "\n")
VOCAB = [k.strip() for k in between(SYS, "Allowed sound_cues keys: ", None).split(",")]

# Ranges the app's SoundscapeSelector expects; the production prompt does not state them.
CUE_SCALES = ("'intensity' is 1 (faint) to 4 (strong). 'prominence' is 1 to 100: how much the sound stands out in "
              "the mix (it sets the volume; 0 would make it silent). 'density_per_min' is how many times a oneshot is "
              "heard per minute (0 for a bed).")
INTRO = "You are a book-processing extractor. A novel is read one chunk at a time, in order. "
LAYOUT = ("The CURRENT chunk is shown cut into numbered lines (L0, L1, ...) and grouped into paragraphs exactly as in "
          "the book; each line is marked (speech) or (narration). ")


def render(speakers=None):
    out, para = [], None
    for i, s in enumerate(SEGS):
        if s["paragraph"] != para:
            para = s["paragraph"]
            out.append(f"[Paragraph {para + 1}]")
        who = f" [{speakers[i]}]" if speakers else ""
        out.append(f"L{i} ({s['kind'].lower()}){who}: {s['text']}")
    return "\n".join(out)


def obj(props, order=None):
    return {"type": "object", "properties": props, "required": list(order or props), "additionalProperties": False}


# ---- LM Studio call -------------------------------------------------------------------------
def call(name, system, user, schema, seed, think, max_tokens=4096):
    body = {"model": MODEL, "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "response_format": {"type": "json_schema", "json_schema": {"name": name, "strict": True, "schema": schema}},
            "max_tokens": max_tokens, "temperature": 0.2, "seed": seed,
            "top_k": 40, "top_p": 0.95, "min_p": 0.05, "repeat_penalty": 1.0,
            "reasoning_effort": "high" if think else "none",
            # the phone renders the template with thinking on/off explicitly; ask LM Studio for the same
            "chat_template_kwargs": {"enable_thinking": bool(think)}}
    t0 = time.time()
    r = urllib.request.Request(URL, data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
                               headers={"Content-Type": "application/json; charset=utf-8"})
    resp = json.loads(urllib.request.urlopen(r, timeout=900).read().decode("utf-8"))
    wall = time.time() - t0
    ch = resp["choices"][0]
    st = resp.get("stats", {})
    u = resp.get("usage", {})
    info = {"pass": name, "wall_s": round(wall, 1), "prompt_tok": u.get("prompt_tokens"),
            "out_tok": u.get("completion_tokens"),
            "think_tok": (u.get("completion_tokens_details") or {}).get("reasoning_tokens", 0),
            "gen_tps": round(st.get("tokens_per_second", 0), 1), "ttft_s": round(st.get("time_to_first_token", 0), 2),
            "stop": st.get("stop_reason", ch.get("finish_reason"))}
    content = ch["message"].get("content") or ""
    try:
        data = json.loads(content)
    except Exception as e:
        raise RuntimeError(f"{name}: INVALID JSON ({info['stop']}): {e}\n{content[-400:]}")
    return data, info, {"system": system, "user": user, "schema": schema, "reply": content,
                        "reasoning": ch["message"].get("reasoning_content") or ""}


def check_keys(name, data, schema):
    if set(data) != set(schema["required"]):
        raise RuntimeError(f"{name}: schema NOT enforced, keys {sorted(data)}")


# ---- the passes -----------------------------------------------------------------------------
def pass_cast(seed):
    system = (INTRO + "For the CURRENT chunk you do ONE job only: list the people in it, as JSON with a single "
              "section 'cast'.\n[cast] " + P_CAST)
    user = "[Roster so far]\n(empty - this is the first chunk)\n[Current chunk]\n" + render() + "\n[Output]"
    schema = obj({"cast": PROD_SCHEMA["properties"]["cast"]})
    data, info, log = call("cast", system, user, schema, seed, 1 in THINK)
    check_keys("cast", data, schema)
    return data["cast"], info, log


def cast_block(cast):
    return "\n".join(f"- {c['canonical_name']} (aliases: {', '.join(c['aliases']) or 'none'}; {c['gender']}, {c['age']})"
                     for c in cast)


def pass_speakers(cast, seed):
    names = [c["canonical_name"] for c in cast]
    system = (INTRO + "For the CURRENT chunk you do ONE job only: say WHO SPEAKS each speech line. " + LAYOUT +
              "Narration lines are already assigned to the Narrator; do not answer for them. For every speech line give "
              "the speaker's canonical name from the cast below. Prose keeps one speaker per paragraph: the speech lines of "
              "one paragraph are normally all said by the same person, and the narration in that paragraph (a speech tag "
              "such as 'she said', or an action) usually tells you who it is. In a conversation the next paragraph is "
              "usually the other person answering. Follow the conversation turn by turn. Do NOT invent new speakers beyond "
              "the cast. When a speaker truly cannot be determined, use 'Unknown' (never the Narrator).")
    user = "[Cast]\n" + cast_block(cast) + "\n[Current chunk]\n" + render() + "\n[Output]"
    choice = {"enum": names + ["Unknown"]}
    schema = obj({f"L{i}": choice for i in SPEECH})
    data, info, log = call("speakers", system, user, schema, seed, 2 in THINK)
    check_keys("speakers", data, schema)
    speakers = ["Narrator" if s["kind"] == "NARRATION" else data[f"L{i}"] for i, s in enumerate(SEGS)]
    return speakers, info, log


def pass_scenes(cast, speakers, seed):
    names = [c["canonical_name"] for c in cast]
    system = (INTRO + "For the CURRENT chunk you do ONE job only: split it into SCENES. " + LAYOUT +
              "Each line also shows who speaks it. Split the chunk into ordered, non-overlapping scenes that together "
              "cover every line. " + P_SCENE_RULES + " Give each scene only its 'start_line' (the number of its FIRST "
              "line): a scene runs until the next scene starts, so the first scene starts at line 0 and the start lines "
              "go up strictly. Each scene also has " + P_SCENE_FIELDS + ".")
    user = "[Cast]\n" + cast_block(cast) + "\n[Current chunk]\n" + render(speakers) + "\n[Output]"
    scene = obj({"start_line": {"enum": list(range(N))},
                 "description": {"type": "string"},
                 "valence": {"type": "number"}, "arousal": {"type": "number"},
                 "participants": {"type": "array", "items": {"enum": names}},
                 "continues_open": {"type": "boolean"}, "open_at_end": {"type": "boolean"},
                 "pov_character": {"enum": names + [""]}})
    schema = obj({"scenes": {"type": "array", "items": scene}})
    data, info, log = call("scenes", system, user, schema, seed, 3 in THINK)
    check_keys("scenes", data, schema)
    scenes = data["scenes"]
    starts = [s["start_line"] for s in scenes]
    valid = bool(starts) and starts[0] == 0 and all(b > a for a, b in zip(starts, starts[1:]))
    info["scene_starts_valid"] = valid
    if not valid:  # repair so the chain can continue; reported as a failure
        seen, fixed = set(), []
        for s in sorted(scenes, key=lambda s: s["start_line"]):
            if s["start_line"] not in seen:
                seen.add(s["start_line"]); fixed.append(s)
        fixed[0]["start_line"] = 0
        scenes = fixed
    for k, s in enumerate(scenes):
        s["end_line"] = scenes[k + 1]["start_line"] - 1 if k + 1 < len(scenes) else N - 1
    return scenes, info, log


def pass_sound(scenes, seed):
    system = (INTRO + "For the CURRENT chunk you do ONE job only: choose the SOUNDSCAPE (ambience and sound effects) for "
              "each of its scenes, which are already decided. Give every scene a list 'sound_cues' (it may be empty). "
              + P_CUES + " " + CUE_SCALES + "\nAllowed sound_cues keys: " + ", ".join(VOCAB))
    parts = []
    for k, s in enumerate(scenes):
        text = "\n".join(SEGS[i]["text"] for i in range(s["start_line"], s["end_line"] + 1))
        parts.append(f"[scene_{k + 1}] {s['description']} (mood: valence {s['valence']}, arousal {s['arousal']})\n{text}")
    user = "[Scenes]\n" + "\n\n".join(parts) + "\n[Output]"
    cue = PROD_SCHEMA["properties"]["scene_breakdown"]["items"]["properties"]["sound_cues"]
    cue = json.loads(json.dumps(cue))
    cue["items"]["properties"]["key"] = {"enum": VOCAB}
    schema = obj({f"scene_{k + 1}": cue for k in range(len(scenes))})
    data, info, log = call("sound", system, user, schema, seed, 4 in THINK)
    check_keys("sound", data, schema)
    for k, s in enumerate(scenes):
        s["sound_cues"] = data[f"scene_{k + 1}"]
    return info, log


# ---- scoring --------------------------------------------------------------------------------
def score_speakers(speakers):
    wrong = []
    for i, tok in GOLD.items():
        if i.startswith("_"):
            continue
        got = speakers[int(i)]
        if tok not in got.lower():
            wrong.append(f"L{i} {SEGS[int(i)]['text'][:45]!r}: got '{got}', want *{tok}*")
    return len(GOLD) - 1 - len(wrong), wrong


def run(seed):
    out, infos, logs = [], [], {}
    P = out.append
    cast, i1, logs["cast"] = pass_cast(seed); infos.append(i1)
    speakers, i2, logs["speakers"] = pass_speakers(cast, seed); infos.append(i2)
    scenes, i3, logs["scenes"] = pass_scenes(cast, speakers, seed); infos.append(i3)
    i4, logs["sound"] = pass_sound(scenes, seed); infos.append(i4)

    right, wrong = score_speakers(speakers)
    P(f"=== seed {seed}  think={sorted(THINK) or 'off'}")
    for i in infos:
        P("   " + json.dumps(i))
    P(f"   TOTAL wall {sum(i['wall_s'] for i in infos):.1f}s, prompt tok {sum(i['prompt_tok'] for i in infos)}, "
      f"out tok {sum(i['out_tok'] for i in infos)}")
    P("CAST")
    for c in cast:
        P(f"   {c['canonical_name']} ({c['gender']}, {c['age']}, {c['role']}, {c['prominence']}) aliases={c['aliases']}")
    P(f"SPEAKERS {right}/{len(GOLD) - 1} correct" + ("" if not wrong else "\n   WRONG " + "\n   WRONG ".join(wrong)))
    P(f"SCENES {len(scenes)} (starts valid: {i3['scene_starts_valid']})")
    for s in scenes:
        P(f"   L{s['start_line']}-{s['end_line']}: {s['description']} | v={s['valence']} a={s['arousal']} "
          f"pov='{s['pov_character']}' parts={s['participants']} open={s['continues_open']}/{s['open_at_end']}")
        P(f"      cues: " + ", ".join(f"{c['key']}({c['role']},{c['distance']},i{c['intensity']},p{c['prominence']},"
                                     f"d{c['density_per_min']})" for c in s["sound_cues"]))
    # Production-shaped result, so the phone port / app can consume the same thing.
    result = {"cast": cast, "scene_breakdown": scenes,
              "ner_block": [{"line": s["text"], "character": speakers[i], "canonical_name": speakers[i]}
                            for i, s in enumerate(SEGS)]}
    stem = os.path.join(D, f"{TAG}_seed{seed}")
    json.dump(result, open(stem + ".json", "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    json.dump(logs, open(stem + ".log.json", "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    return "\n".join(out), right


reports, scores = [], []
for seed in SEEDS:
    text, right = run(seed)
    reports.append(text); scores.append(right)
    sys.stdout.buffer.write((text + "\n").encode("utf-8")); sys.stdout.flush()
summary = f"SUMMARY {TAG}: speakers correct per seed {scores} of {len(GOLD) - 1}"
reports.append(summary)
print(summary)
open(os.path.join(D, f"{TAG}.report.txt"), "w", encoding="utf-8").write("\n\n".join(reports))
