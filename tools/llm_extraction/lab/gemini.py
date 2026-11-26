"""Gemini API client (generateContent, REST, no SDK) with the JSON schema enforced by the server.

The key is read from GEMINI_API_KEY or the file named by GEMINI_KEY_FILE (outside the repo), never from
the lab. Free-tier quota is per Cloud project and small (requests per day, 20 for gemini-3.8-flash), and
failed requests count against it: the client never retries a daily 429 and retries a 503 only once."""
import json, os, time, urllib.request, urllib.error

URL = "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"


def _key():
    k = os.environ.get("GEMINI_API_KEY", "").strip()
    if not k and os.environ.get("GEMINI_KEY_FILE"):
        k = open(os.environ["GEMINI_KEY_FILE"], encoding="utf-8").read().strip()
    if not k:
        raise SystemExit("set GEMINI_API_KEY or GEMINI_KEY_FILE")
    return k


_BOUNDS = ("minimum", "maximum", "minItems", "maxItems")


def _relax(schema, n=40):
    """Gemini rejects schemas whose grammar has 'too many states' (the sound pass: a 140-key enum in every
    cue of 6 scenes, integer ranges, array limits). Long enums become plain strings and number / array
    bounds are dropped; the reply is brought back inside them by `_snap`."""
    if isinstance(schema, dict):
        out = {k: _relax(v, n) for k, v in schema.items() if k not in _BOUNDS}
        if len(schema.get("enum", [])) > n:
            out.pop("enum")
        return out
    if isinstance(schema, list):
        return [_relax(v, n) for v in schema]
    return schema


def _snap(data, schema):
    """Back inside the original schema: a string outside its enum -> the closest value (else left as is,
    scored as wrong); numbers clamped to minimum/maximum; arrays cut to maxItems."""
    import difflib
    if not isinstance(schema, dict):
        return data
    if "enum" in schema and isinstance(data, str) and data not in schema["enum"]:
        m = difflib.get_close_matches(data, [e for e in schema["enum"] if isinstance(e, str)], n=1, cutoff=0.6)
        return m[0] if m else data
    if isinstance(data, (int, float)) and not isinstance(data, bool):
        if "minimum" in schema:
            data = max(schema["minimum"], data)
        if "maximum" in schema:
            data = min(schema["maximum"], data)
        return data
    if isinstance(data, dict) and "properties" in schema:
        return {k: _snap(v, schema["properties"].get(k, {})) for k, v in data.items()}
    if isinstance(data, list) and "items" in schema:
        data = [_snap(v, schema["items"]) for v in data]
        return data[:schema["maxItems"]] if "maxItems" in schema else data
    return data


def call(model, system, user, schema, seed=1, max_tokens=32000, thinking="LOW", timeout=600):
    """-> (data or None, info, raw text). info: prompt/out/think tokens, finish reason, wall seconds.
    A schema Gemini cannot compile is sent again relaxed (long enums, then all enums, then the top-level keys in halves; info['relaxed'])."""
    data, info, text = _call(model, system, user, schema, seed, max_tokens, thinking, timeout)
    for n in (40, 0):  # long enums first, then every enum
        if data is not None or "too many states" not in str(info.get("error")):
            break
        data, info, text = _call(model, system, user, _relax(schema, n), seed, max_tokens, thinking, timeout)
        info["relaxed"] = f"enums > {n}"
        if data is not None:
            data = _snap(data, schema)
    keys = list(schema.get("properties", {}))
    if data is None and "too many states" in str(info.get("error")) and len(keys) > 1:
        # Still too big (the sound pass with many scenes): same prompt, the top-level keys asked in halves
        # (each half's schema relaxed), replies merged. Costs extra requests only on such chunks.
        half = len(keys) // 2
        parts, infos = [], []
        for ks in (keys[:half], keys[half:]):
            sub = {**schema, "properties": {k: schema["properties"][k] for k in ks},
                   "required": [k for k in schema.get("required", []) if k in ks]}
            d, inf, _ = call(model, system, user, sub, seed, max_tokens, thinking, timeout)
            parts.append(d); infos.append(inf)
        info = {**infos[-1], "relaxed": "split", "prompt_tok": sum(x.get("prompt_tok") or 0 for x in infos),
                "out_tok": sum(x.get("out_tok") or 0 for x in infos)}
        data = None if any(d is None for d in parts) else {k: v for d in parts for k, v in d.items()}
        if data is None:
            info["error"] = next((x.get("error") for x in infos if x.get("error")), "split failed")
        text = json.dumps(data) if data else ""
    return data, info, text


def _call(model, system, user, schema, seed, max_tokens, thinking, timeout):
    gen = {"responseMimeType": "application/json", "responseJsonSchema": schema, "maxOutputTokens": max_tokens,
           "seed": seed, "temperature": 0.2}
    if thinking:
        gen["thinkingConfig"] = {"thinkingLevel": thinking}
    body = {"systemInstruction": {"parts": [{"text": system}]},
            "contents": [{"role": "user", "parts": [{"text": user}]}], "generationConfig": gen}
    req = urllib.request.Request(URL.format(model=model), data=json.dumps(body).encode("utf-8"), method="POST",
                                 headers={"Content-Type": "application/json", "x-goog-api-key": _key()})
    t0 = time.time()
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                resp = json.loads(r.read().decode("utf-8"))
            break
        except urllib.error.HTTPError as e:
            msg = e.read().decode("utf-8", "replace")
            # Failed requests count against the free daily quota too (a 503 'high demand' burned 4 of 20 per
            # chunk): a 503/500 is retried once after a minute, a per-minute 429 up to 3 times, a daily 429 never.
            daily = "PerDay" in msg or "per day" in msg
            if (e.code == 429 and not daily and attempt < 3) or (e.code in (500, 503) and attempt < 1):
                time.sleep(60 * (attempt + 1))
                continue
            return None, {"error": f"HTTP {e.code}: {msg[:600]}", "wall_s": round(time.time() - t0, 1)}, ""
    cand = (resp.get("candidates") or [{}])[0]
    text = "".join(p.get("text", "") for p in cand.get("content", {}).get("parts", []) if not p.get("thought"))
    u = resp.get("usageMetadata", {})
    info = {"prompt_tok": u.get("promptTokenCount"), "out_tok": u.get("candidatesTokenCount"),
            "think_tok": u.get("thoughtsTokenCount", 0), "stop": cand.get("finishReason"),
            "wall_s": round(time.time() - t0, 1), "model_version": resp.get("modelVersion")}
    try:
        return json.loads(text), info, text
    except json.JSONDecodeError:
        info["error"] = "reply is not JSON"
        return None, info, text
