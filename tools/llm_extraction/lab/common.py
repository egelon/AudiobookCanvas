"""Shared plumbing for the local-model extraction lab: data loading, LM Studio calls, line rendering."""
import json, os, time, urllib.request, urllib.error

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA = os.path.join(ROOT, "data")
# LAB_BACKEND=openrouter sends every call to OpenRouter (Gemma 3 4B, Parasail bf16) instead of LM Studio;
# LAB_RUNS then names a separate (gitignored) run folder so the two models' results never mix.
BACKEND = os.environ.get("LAB_BACKEND", "lmstudio")
# LAB_BOOK picks the book: data/reference_<book>.json + data/segments_<book>.json. Default = the gpt-5.4
# reference of book 1; 'pdnc_<Novel>' = a PDNC novel with human speaker labels (pdnc_prepare.py). Any other
# book gets its own run folder (the LAB_RUNS name + '_<book>'), so books never mix either.
BOOK = os.environ.get("LAB_BOOK", "book1")
RUNS = os.path.join(ROOT, os.environ.get("LAB_RUNS", "runs") + ("" if BOOK == "book1" else "_" + BOOK))
URL = "http://192.168.100.240:1234/api/v0/chat/completions"
MODEL = "gemma-4-e4b-it-qat"
# The phone spike's sampler (llama_spike_jni.cpp) — keep identical so results transfer.
SAMPLER = {"temperature": 0.2, "top_k": 40, "top_p": 0.95, "min_p": 0.05, "repeat_penalty": 1.0}


def load_json(path):
    return json.load(open(path, encoding="utf-8"))


def save_json(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    json.dump(obj, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


REF = load_json(os.path.join(DATA, f"reference_{BOOK}.json"))
SEGS = {c["index"]: c["segments"] for c in load_json(os.path.join(DATA, f"segments_{BOOK}.json"))}
VOCAB = [k.strip() for k in open(os.path.join(DATA, "vocab.txt"), encoding="utf-8").read().split(",") if k.strip()]
FULL_CAST = {c["canonical_name"]: c for c in REF["full_cast"] if c["canonical_name"] not in ("Narrator", "Unknown")}


_CORR = None


def corrections():
    """{chunk: {line: speaker}}: reference mistakes confirmed by the judges, per book
    (data/ref_corrections.json for book 1, data/ref_corrections_<book>.json otherwise; none = {})."""
    global _CORR
    if _CORR is None:
        path = os.path.join(DATA, "ref_corrections.json" if BOOK == "book1" else f"ref_corrections_{BOOK}.json")
        _CORR = load_json(path) if os.path.exists(path) else {}
    return _CORR


def chunk(i):
    return REF["chunks"][i]


def segments(i):
    """Splitter segments of chunk i: input_line, kind (SPEECH/NARRATION), text, absolute byte offsets."""
    return SEGS[i]


def ref_at(i, off):
    """Reference ner entry covering absolute byte `off` (None = gpt-5.4 dropped that text)."""
    for x in chunk(i)["reference"]["ner_block"]:
        if x["start_offset"] <= off < x["end_offset"]:
            return x
    return None


def ref_for_segment(i, seg):
    """Reference entry for a segment: the one covering its first non-quote character, else its middle."""
    for off in (seg["start_offset"] + 1, (seg["start_offset"] + seg["end_offset"]) // 2, seg["start_offset"]):
        x = ref_at(i, off)
        if x:
            return x
    return None


RAW_URL = "http://192.168.100.240:1234/v1/completions"


def render_gemma(system, user, think=False):
    """Gemma 4 chat template exactly as the phone spike renders it (data/phone_spike/en.prompt.txt)."""
    return ("<|turn>system\n" + ("<|think|>\n" if think else "") + system + "<turn|>\n<|turn>user\n" + user
            + "<turn|>\n<|turn>model\n")


def call(system, user, schema, seed, think=False, max_tokens=8192, name="out", mode="raw"):
    """mode 'raw' (default): the rendered template on /v1/completions with the JSON-schema grammar from
    the FIRST token -- no free thinking, like the phone with thinking off. mode 'chat': /api/v0 chat, where
    LM Studio lets Gemma think before the JSON (unprompted; reasoning_effort cannot stop it)."""
    if BACKEND == "gemini":
        # Gemini API (lab/gemini.py): GEMINI_MODEL, GEMINI_THINKING (default MINIMAL = closest to the phone's
        # thinking off); the server enforces the schema.
        from . import gemini
        data, info, text = gemini.call(os.environ.get("GEMINI_MODEL", "gemini-3.5-flash-lite"), system, user, schema,
                                       seed=seed, max_tokens=max(max_tokens, 8192),
                                       thinking=os.environ.get("GEMINI_THINKING", "MINIMAL") or None)
        info.setdefault("stop", "error" if info.get("error") else "stop")
        info["ok"] = data is not None
        return data, info, {"system": system, "user": user, "schema": schema, "content": text, "reasoning": ""}
    if BACKEND == "openrouter":
        if OR_SCHEMA_MODE == "prompt":
            return _call_openrouter_prompt(system, user, schema, seed, max_tokens, name)
        return _call_openrouter(system, user, schema, seed, max_tokens, name)
    if mode == "raw":
        return _call_raw(system, user, schema, seed, think, max_tokens, name)
    return _call_chat(system, user, schema, seed, think, max_tokens, name)


def _post(url, body):
    req = urllib.request.Request(url, data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
                                 headers={"Content-Type": "application/json; charset=utf-8"})
    for attempt in range(4):
        try:
            return json.loads(urllib.request.urlopen(req, timeout=1800).read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            detail = e.read()[:500].decode("utf-8", "replace")
            if attempt == 3:
                raise RuntimeError(f"HTTP {e.code}: {detail}")
            time.sleep(10 * (attempt + 1))
        except urllib.error.URLError:
            if attempt == 3:
                raise
            time.sleep(5)


OR_URL = "https://openrouter.ai/api/v1/chat/completions"
OR_MODEL = os.environ.get("OR_MODEL", "google/gemma-3-4b-it")
OR_PROVIDER = os.environ.get("OR_PROVIDER", "parasail/bf16")  # "" = let OpenRouter route
# OR_SCHEMA_MODE=prompt: for endpoints WITHOUT structured outputs (e.g. the free Nemotron reasoning model):
# the JSON Schema goes into the system prompt, the reply is validated, and errors are asked back (see
# _call_openrouter_prompt). OR_TEMP / OR_TOP_P override the sampler; OR_MAX_TOKENS the output budget
# (a reasoning model spends most of it thinking).
OR_SCHEMA_MODE = os.environ.get("OR_SCHEMA_MODE", "native")
# OR_REASONING=on|off sends reasoning.enabled (thinking models such as Gemma 4 26B); unset = not sent.
OR_REASONING = os.environ.get("OR_REASONING", "")


# The owner's key lives in the repo's git-ignored .secrets/ folder (root CLAUDE.md); env vars override it.
OR_DEFAULT_KEY_FILE = os.path.join(os.path.dirname(os.path.dirname(ROOT)), ".secrets", "openrouter_key")


def _or_key():
    k = os.environ.get("OPENROUTER_API_KEY")
    path = os.environ.get("OPENROUTER_KEY_FILE") or OR_DEFAULT_KEY_FILE
    if not k and os.path.exists(path):
        k = open(path, encoding="utf-8").read().strip()
    if not k:
        raise RuntimeError("set OPENROUTER_API_KEY or OPENROUTER_KEY_FILE, or put the key in .secrets/openrouter_key")
    return k


def _or_stream(body):
    """One streamed completion; returns (text, finish_reason, usage, provider). Stops reading as soon as the
    text is a complete JSON value: OpenRouter's Gemma 3 providers keep generating invisible tokens after
    the object closes (to max_tokens) - reading on would only burn time."""
    data_b = json.dumps(dict(body, stream=True, usage={"include": True}), ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(OR_URL, data=data_b, headers={
        "Content-Type": "application/json; charset=utf-8", "Authorization": "Bearer " + _or_key()})
    text, fin, usage, prov = "", None, {}, None
    with urllib.request.urlopen(req, timeout=600) as r:
        for line in r:
            line = line.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            payload = line[5:].strip()
            if payload == "[DONE]":
                break
            ev = json.loads(payload)
            if "error" in ev:
                raise RuntimeError(json.dumps(ev["error"])[:300])
            prov = ev.get("provider", prov)
            usage = ev.get("usage") or usage
            for ch in ev.get("choices", []):
                text += (ch.get("delta") or {}).get("content") or ""
                fin = ch.get("finish_reason") or fin
            if text.rstrip().endswith("}"):
                try:
                    json.loads(text)
                    return text, fin or "stop", usage, prov
                except ValueError:
                    pass
            if len(text) > 64 and not text[-64:].strip():
                # whitespace runaway: the model wants to stop but the grammar still requires a key
                return text, "ws_runaway", usage, prov
    return text, fin, usage, prov


def salvage_object(text):
    """Repair a JSON object cut off mid-way (whitespace runaway): cut at the last comma at ANY depth after
    which the text closes cleanly, close the open brackets, and parse. Incomplete trailing members are
    dropped; missing fields are left to the pass decoders' defaults. None if nothing usable."""
    t = text.strip()
    if not t.startswith("{"):
        return None
    stack, in_str, esc, cuts = [], False, False, []
    for k, ch in enumerate(t):
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
        elif ch in "{[":
            stack.append("}" if ch == "{" else "]")
        elif ch in "}]":
            if stack:
                stack.pop()
            cuts.append((k + 1, "".join(reversed(stack))))  # after a closed container
        elif ch == ",":
            cuts.append((k, "".join(reversed(stack))))
    for k, closer in reversed(cuts):
        try:
            v = json.loads(t[:k] + closer)
            if isinstance(v, dict):
                return v
        except ValueError:
            continue
    return None


def _call_openrouter(system, user, schema, seed, max_tokens, name):
    """Gemma 3 (no thinking) through OpenRouter chat completions with the JSON-schema response format,
    pinned to one provider. Phone sampler minus min_p (Parasail does not take it).
    The providers do NOT enforce 'required' (the model may close the object early), so missing TOP-LEVEL
    keys are asked again with a schema of only those keys (same prompt), merged, up to 3 times; missing
    nested fields are defaulted by the pass decoders. Not needed on the phone (llama.cpp grammar is strict)."""
    msgs = [{"role": "system", "content": system}, {"role": "user", "content": user}]
    if OR_PROVIDER:
        s = {k: v for k, v in SAMPLER.items() if k not in ("min_p", "repeat_penalty")}
        base = {"model": OR_MODEL, "messages": msgs, "max_tokens": max_tokens, "seed": seed, **s,
                "repetition_penalty": SAMPLER["repeat_penalty"],
                "provider": {"only": [OR_PROVIDER], "allow_fallbacks": False, "require_parameters": True}}
    else:  # unpinned (e.g. a :free endpoint): only the sampler params every endpoint takes
        base = {"model": OR_MODEL, "messages": msgs, "max_tokens": max_tokens, "seed": seed,
                "temperature": SAMPLER["temperature"], "top_p": SAMPLER["top_p"],
                }
    if OR_REASONING in ("on", "off"):
        base["reasoning"] = {"enabled": OR_REASONING == "on"}
    t0 = time.time()
    data, texts, info = None, [], {"prompt_tok": 0, "out_tok": 0, "think_tok": 0, "gen_tps": 0, "fill_calls": 0}
    want = schema
    for rnd in range(4):
        body = dict(base, response_format={"type": "json_schema",
                                           "json_schema": {"name": name, "strict": True, "schema": want}})
        for attempt in range(6):
            try:
                text, fin, u, prov = _or_stream(body)
                break
            except urllib.error.HTTPError as e:
                err = f"HTTP {e.code}: " + e.read()[:300].decode("utf-8", "replace")
            except (urllib.error.URLError, TimeoutError, ConnectionError, RuntimeError, ValueError) as e:
                err = repr(e)
            if attempt == 5:
                raise RuntimeError(err)
            time.sleep(5 * (attempt + 1))
        texts.append(text)
        info["prompt_tok"] += u.get("prompt_tokens") or 0
        info["out_tok"] += u.get("completion_tokens") or 0
        info["provider"], info["stop"] = prov, fin
        try:
            part = json.loads(text)
        except ValueError:
            part = salvage_object(text)  # runaway / cut: keep the complete top-level members
            info["salvaged"] = info.get("salvaged", 0) + 1
        if not isinstance(part, dict):
            break
        data = part if data is None else {**data, **part}
        if schema.get("type") != "object":
            break
        missing = [k for k in schema.get("required", []) if k not in data]
        info["missing"] = len(missing)
        if not missing:
            info["stop"] = "stop"
            break
        if rnd == 3:
            break
        info["fill_calls"] += 1
        want = dict(schema, properties={k: schema["properties"][k] for k in missing}, required=missing)
    if data is not None and info.get("missing"):
        info["stop"] = "incomplete"
    info["wall_s"] = round(time.time() - t0, 1)
    raw = {"system": system, "user": user, "schema": schema,
           "content": json.dumps(data, ensure_ascii=False) if data is not None else (texts[-1] if texts else ""),
           "parts": texts, "reasoning": ""}
    if info.get("stop") == "incomplete":
        data = data  # decoders default what is still missing; scored as such
    info["ok"] = data is not None
    return data, info, raw


def compact_schema(schema, min_len=150):
    """Move every sub-schema that occurs more than once (and is not tiny) into $defs, so a schema with one
    key per line / scene is short enough to put in a prompt. Validates identically."""
    counts, defs, names = {}, {}, {}

    def walk(x):
        if isinstance(x, dict):
            j = json.dumps(x, sort_keys=True)
            if len(j) >= min_len:
                counts[j] = counts.get(j, 0) + 1
            for v in x.values():
                walk(v)
        elif isinstance(x, list):
            for v in x:
                walk(v)

    def rebuild(x, top=False):
        if isinstance(x, dict):
            j = json.dumps(x, sort_keys=True)
            if not top and counts.get(j, 0) > 1:
                if j not in names:
                    names[j] = f"d{len(names) + 1}"
                    defs[names[j]] = rebuild(x, top=True)
                return {"$ref": "#/$defs/" + names[j]}
            return {k: rebuild(v) for k, v in x.items()}
        if isinstance(x, list):
            return [rebuild(v) for v in x]
        return x
    walk(schema)
    out = rebuild(schema, top=True)
    if defs:
        out["$defs"] = defs
    return out


def _json_from_text(text):
    """The JSON object in a free-form reply (code fences / stray prose tolerated); None if there is none."""
    t = (text or "").strip()
    a, b = t.find("{"), t.rfind("}")
    if a < 0:
        return None
    if b > a:
        try:
            v = json.loads(t[a:b + 1])
            if isinstance(v, dict):
                return v
        except ValueError:
            pass
    return salvage_object(t[a:])


def _or_stream_chat(body):
    """Streamed chat completion that also collects the reasoning: (content, reasoning, finish, usage, provider)."""
    data_b = json.dumps(dict(body, stream=True, usage={"include": True}), ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(OR_URL, data=data_b, headers={
        "Content-Type": "application/json; charset=utf-8", "Authorization": "Bearer " + _or_key()})
    text, reas, fin, usage, prov = "", "", None, {}, None
    with urllib.request.urlopen(req, timeout=900) as r:
        for line in r:
            line = line.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            payload = line[5:].strip()
            if payload == "[DONE]":
                break
            ev = json.loads(payload)
            if "error" in ev:
                raise RuntimeError(json.dumps(ev["error"])[:300])
            prov = ev.get("provider", prov)
            usage = ev.get("usage") or usage
            for ch in ev.get("choices", []):
                d = ch.get("delta") or {}
                text += d.get("content") or ""
                reas += d.get("reasoning") or ""
                fin = ch.get("finish_reason") or fin
    return text, reas, fin, usage, prov


def _call_openrouter_prompt(system, user, schema, seed, max_tokens, name):
    """A model WITHOUT structured outputs: the (compacted) JSON Schema is appended to the system prompt;
    the reply's JSON is validated with jsonschema and, when invalid, the errors are sent back in the same
    conversation for a corrected full object (up to 2 rounds). The last parseable object is kept even if
    still invalid (decoders default/skip what is wrong; info['schema_errors'] counts what was left)."""
    import jsonschema
    comp = compact_schema(schema)
    sys_full = (system + "\n\nReply with ONLY one JSON object - no code fences, no text before or after it - that "
                "is valid against this JSON Schema (every listed property is required; enum values must be "
                "copied exactly):\n" + json.dumps(comp, ensure_ascii=False, separators=(",", ":")))
    validator = jsonschema.Draft202012Validator(comp)
    msgs = [{"role": "system", "content": sys_full}, {"role": "user", "content": user}]
    samp = {"temperature": float(os.environ.get("OR_TEMP", SAMPLER["temperature"])),
            "top_p": float(os.environ.get("OR_TOP_P", SAMPLER["top_p"]))}
    budget = int(os.environ.get("OR_MAX_TOKENS", max_tokens))
    base = {"model": OR_MODEL, "max_tokens": budget, "seed": seed, **samp, "reasoning": {"enabled": True}}
    if OR_PROVIDER:
        base["provider"] = {"only": [OR_PROVIDER], "allow_fallbacks": False}
    t0 = time.time()
    info = {"prompt_tok": 0, "out_tok": 0, "think_tok": 0, "gen_tps": 0, "fill_calls": 0}
    data, texts, reasons, errs = None, [], [], []
    for rnd in range(3):
        for attempt in range(6):
            try:
                text, reas, fin, u, prov = _or_stream_chat(dict(base, messages=msgs))
                break
            except urllib.error.HTTPError as e:
                err = f"HTTP {e.code}: " + e.read()[:300].decode("utf-8", "replace")
            except (urllib.error.URLError, TimeoutError, ConnectionError, RuntimeError, ValueError) as e:
                err = repr(e)
            if attempt == 5:
                raise RuntimeError(err)
            time.sleep(10 * (attempt + 1))
        texts.append(text)
        reasons.append(reas)
        info["prompt_tok"] += u.get("prompt_tokens") or 0
        info["out_tok"] += u.get("completion_tokens") or 0
        info["think_tok"] += (u.get("completion_tokens_details") or {}).get("reasoning_tokens") or 0
        info["provider"], info["stop"] = prov, fin
        part = _json_from_text(text)
        if part is not None:
            data = part
        errs = ([f"{'/'.join(map(str, e.absolute_path)) or '(top)'}: {e.message[:200]}"
                 for e in validator.iter_errors(data)] if data is not None else ["no JSON object found in the reply"])
        if not errs or rnd == 2:
            break
        info["fill_calls"] += 1
        msgs = msgs + [{"role": "assistant", "content": text or "(empty)"},
                       {"role": "user", "content": "That reply is not valid against the JSON Schema:\n- "
                        + "\n- ".join(errs[:25]) + "\nReply again with the complete corrected JSON object only."}]
    info["schema_errors"] = len(errs) if data is not None else -1
    if data is not None:
        info["stop"] = "invalid" if errs else "stop"
    info["wall_s"] = round(time.time() - t0, 1)
    raw = {"system": sys_full, "user": user, "schema": schema,
           "content": json.dumps(data, ensure_ascii=False) if data is not None else (texts[-1] if texts else ""),
           "parts": texts, "reasoning": "\n\n=====\n\n".join(reasons)}
    info["ok"] = data is not None
    return data, info, raw


def _call_raw(system, user, schema, seed, think, max_tokens, name):
    prompt = render_gemma(system, user, think)
    body = {"model": MODEL, "prompt": prompt, "max_tokens": max_tokens, "seed": seed, **SAMPLER,
            "response_format": {"type": "json_schema", "json_schema": {"name": name, "strict": True, "schema": schema}}}
    t0 = time.time()
    resp = _post(RAW_URL, body)
    ch = resp["choices"][0]
    u = resp.get("usage", {})
    text = ch.get("text") or ""
    info = {"wall_s": round(time.time() - t0, 1), "prompt_tok": u.get("prompt_tokens"),
            "out_tok": u.get("completion_tokens"), "think_tok": 0, "gen_tps": 0,
            "stop": ch.get("finish_reason")}
    raw = {"system": system, "user": user, "schema": schema, "content": text, "reasoning": ""}
    data = None
    if info["stop"] == "stop":
        try:
            data = json.loads(text)
        except Exception:
            data = None
    info["ok"] = data is not None
    return data, info, raw


def _call_chat(system, user, schema, seed, think=False, max_tokens=8192, name="out"):
    """One constrained chat completion. Returns (data, info, raw). Raises on transport/JSON failure."""
    body = {"model": MODEL,
            "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
            "response_format": {"type": "json_schema", "json_schema": {"name": name, "strict": True, "schema": schema}},
            "max_tokens": max_tokens, "seed": seed, **SAMPLER,
            "reasoning_effort": "high" if think else "none"}
    t0 = time.time()
    req = urllib.request.Request(URL, data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
                                 headers={"Content-Type": "application/json; charset=utf-8"})
    for attempt in range(4):
        try:
            resp = json.loads(urllib.request.urlopen(req, timeout=1800).read().decode("utf-8"))
            break
        except urllib.error.HTTPError as e:
            detail = e.read()[:500].decode("utf-8", "replace")
            if attempt == 3:
                raise RuntimeError(f"HTTP {e.code}: {detail}")
            time.sleep(10 * (attempt + 1))
        except urllib.error.URLError:
            if attempt == 3:
                raise
            time.sleep(5)
    wall = time.time() - t0
    ch = resp["choices"][0]
    st, u = resp.get("stats", {}), resp.get("usage", {})
    msg = ch["message"]
    info = {"wall_s": round(wall, 1), "prompt_tok": u.get("prompt_tokens"), "out_tok": u.get("completion_tokens"),
            "think_tok": (u.get("completion_tokens_details") or {}).get("reasoning_tokens", 0),
            "gen_tps": round(st.get("tokens_per_second", 0) or 0, 1), "stop": st.get("stop_reason", ch.get("finish_reason"))}
    raw = {"system": system, "user": user, "schema": schema, "content": msg.get("content") or "",
           "reasoning": msg.get("reasoning_content") or ""}
    data = None
    if info["stop"] in ("eosFound", "stop"):
        try:
            data = json.loads(raw["content"])
        except Exception:
            data = None
    info["ok"] = data is not None
    return data, info, raw


def obj(props):
    return {"type": "object", "properties": props, "required": list(props), "additionalProperties": False}


def render_lines(segs, labels=None, number=True, max_narr_chars=None, start=0, paragraphs=False):
    """One segment per row: 'L<k> (speech|narration)[ [label]]: text' (k counted from `start`).
    `paragraphs`: an empty line before every segment that opens a paragraph. Only for data whose input lines ARE
    the book's paragraphs (PDNC `_lf`); the app's stored chunks join them, the app keeps the starts beside them."""
    out = []
    for k, s in enumerate(segs, start):
        if paragraphs and k > start and s["input_line"] != segs[k - start - 1]["input_line"]:
            out.append("")
        text = s["text"]
        if max_narr_chars and s["kind"] == "NARRATION" and len(text) > max_narr_chars:
            head = max_narr_chars * 2 // 3
            text = text[:head] + " [...] " + text[-(max_narr_chars - head):]
        tag = f"L{k} " if number else ""
        lab = f" [{labels[k - start]}]" if labels and labels[k - start] else ""
        out.append(f"{tag}({s['kind'].lower()}){lab}: {text}")
    return "\n".join(out)


def utterance_groups(segs, max_tag=40):
    """Rebuilt paragraph groups (the app's text lost its paragraph breaks), using the ONE pattern the
    reference shows to be reliable: speech + a short tag starting lowercase ('the orc growled.', 'he said,')
    + speech is the same speaker 24 times out of 29 (chunks 0-9). Everything else stays its own group."""
    gid, out = 0, []
    for k, s in enumerate(segs):
        join = False
        if k >= 1:
            prev = segs[k - 1]
            t = s["text"].lstrip()
            if (s["kind"] == "NARRATION" and prev["kind"] == "SPEECH" and t[:1].islower() and len(t) < max_tag
                    and k + 1 < len(segs) and segs[k + 1]["kind"] == "SPEECH"):
                join = True
            elif (s["kind"] == "SPEECH" and prev["kind"] == "NARRATION" and k >= 2 and out[k - 1] == out[k - 2]):
                join = True
        if not join:
            gid += 1
        out.append(gid)
    return out


def render_grouped(segs, start=0):
    """Like render_lines, but a blank line separates the rebuilt paragraph groups."""
    g = utterance_groups(segs)
    out = []
    for k, s in enumerate(segs):
        if k and g[k] != g[k - 1]:
            out.append("")
        out.append(f"L{k + start} ({s['kind'].lower()}): {s['text']}")
    return "\n".join(out)
