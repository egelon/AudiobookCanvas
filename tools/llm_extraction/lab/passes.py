"""The extraction passes. Each pass = build(chunk, variant, upstream) -> request, decode(reply) -> result,
score(chunk, result) -> (metrics, errors). Prompts live in variants/<pass>/<name>.json (data, not code), so
every experiment is one new variant file and the winning prompts port to Java as plain strings.

Teacher forcing: when tuning a pass in isolation its upstream inputs come from the gpt-5.4 reference."""
from .common import (chunk, segments, ref_for_segment, obj, render_lines, FULL_CAST, VOCAB, corrections)


# ---------------------------------------------------------------- shared helpers
def reference_cast(i):
    """The cast the speaker pass may choose from: roster before this chunk + everyone gpt found in it."""
    c = chunk(i)
    names = [ln.split(" | ")[0] for ln in c["roster_before"].split("\n") if ln.strip()]
    for m in c["reference"]["cast_in_chunk"]:
        if m["canonical_name"] not in names:
            names.append(m["canonical_name"])
    return [FULL_CAST[n] for n in names if n in FULL_CAST]


def cast_block(cast, with_aliases=True, labels=None):
    rows = []
    for m in cast:
        al = [a for a in m.get("aliases", []) if a != m["canonical_name"]]
        extra = f"aliases: {', '.join(al)}; " if with_aliases and al else ""
        if m.get("description"):
            extra = f"{m['description'].strip().rstrip('.')}; " + extra
        if labels:
            rows.append(f"- {labels[m['canonical_name']]} = {m['canonical_name']} ({extra}{m.get('gender', 'unknown')}, "
                        f"{m.get('age', 'unknown')})")
        else:
            rows.append(f"- {m['canonical_name']} ({extra}{m.get('gender', 'unknown')}, {m.get('age', 'unknown')})")
    return "\n".join(rows)


def with_descriptions(i, cast, cast_variant, seed):
    """Teacher-forced cast + the 'description' the local cast pass (same seed) gave each person in its
    latest run on chunks <= i (the chain carries it in the roster)."""
    import os
    from .common import RUNS, load_json
    from .passes2 import names_match
    out = []
    for m in cast:
        want = [m["canonical_name"]] + list(m.get("aliases", []))
        desc = ""
        for j in range(i, -1, -1):
            p = os.path.join(RUNS, "cast", cast_variant, f"c{j}_s{seed}.json")
            if not os.path.exists(p):
                continue
            for e in load_json(p).get("result") or []:
                if e.get("description") and names_match([e["canonical_name"]] + list(e.get("aliases", [])), want):
                    desc = e["description"]
                    break
            if desc:
                break
        out.append(dict(m, description=desc))
    return out


def prev_block(i, n):
    if i == 0 or not n:
        return "(none - this is the first chunk)"
    return "\n".join(s["text"] for s in segments(i - 1)[-n:])


def fill(template, **kw):
    out = template
    for k, v in kw.items():
        out = out.replace("{" + k + "}", v)
    return out


# ---------------------------------------------------------------- speakers
def speakers_build(i, v, upstream=None):
    o = v.get("opts", {})
    cast = upstream["cast"] if upstream else reference_cast(i)
    if o.get("describe_from") and not upstream:
        cast = with_descriptions(i, cast, o["describe_from"], v.get("_seed", 1))
    if o.get("cast_scope") == "chunk" and not upstream:
        present = {m["canonical_name"] for m in chunk(i)["reference"]["cast_in_chunk"]}
        cast = [m for m in cast if m["canonical_name"] in present]
    segs = segments(i)
    if o.get("order_by_mentions"):
        text = " ".join(s["text"] for s in segs).lower()

        def mentions(m):
            forms = {m["canonical_name"]} | set(m.get("aliases", []))
            toks = {t for f in forms for t in f.lower().replace(",", " ").split() if len(t) > 2 and t not in
                    ("the", "lord", "lady", "sir", "king", "prince", "princess", "elder", "unnamed")}
            return sum(text.count(t) for t in toks)
        cast = sorted(cast, key=mentions, reverse=True)
    names = [m["canonical_name"] for m in cast]
    labels = None
    if o.get("short_labels"):
        from .labels import make_labels
        labels = make_labels(cast, " ".join(s["text"] for s in segs), o.get("label_unicode", False),
                             o.get("label_count"))
        if o.get("all_forms"):
            # Every way the model may start writing a person (label, canonical, aliases) is a valid value:
            # a choice list with labels only forces 'Mrs. Walker' into the one label that starts 'Mrs'.
            # "seen" keeps only the aliases this chunk uses (as whole words), so the list stays short.
            from .labels import _counter
            seen = _counter(" ".join(s["text"] for s in segs), "word") if o["all_forms"] == "seen" else None
            forms = []
            for m in cast:
                for f in [labels[m["canonical_name"]], m["canonical_name"]] + [
                        a for a in m.get("aliases", []) if seen is None or seen(a)]:
                    if f and f not in forms and f not in ("Narrator", "Unknown"):
                        forms.append(f)
            names = forms
        else:
            names = [labels[n] for n in names]
    choice = {"enum": names + ["Narrator", "Unknown"]}
    speech = [k for k, s in enumerate(segs) if s["kind"] == "SPEECH"]
    fixed = {}
    if o.get("prefill_tags"):
        from .tags import rules_for
        fixed = rules_for(o)[0](segs, cast, labels)  # explicit name tags: shown as anchors, not asked
        speech = [k for k in speech if k not in fixed]
    if o.get("reason"):
        item = obj({"cue": {"type": "string"}, "speaker": choice})
    else:
        item = choice
    if o.get("echo_chars"):
        n = o["echo_chars"]
        schema = obj({f"L{k}": obj({"text": {"const": segs[k]["text"][:n]}, "speaker": choice}) for k in speech})
    else:
        schema = obj({f"L{k}": item for k in speech})
    cb = cast_block(cast, o.get("aliases", True), labels)
    if o.get("window"):
        # Several calls: each asks only the speech lines of one window, showing `ctx` lines before it.
        W, ctx = o["window"], o.get("window_ctx", 8)
        calls = []
        for a in range(0, len(segs), W):
            b = min(len(segs), a + W)
            ask = [k for k in speech if a <= k < b]
            if not ask:
                continue
            lo = max(0, a - ctx)
            sch = obj({f"L{k}": schema["properties"][f"L{k}"] for k in ask})
            user = fill(v["user"], cast=cb, prev=prev_block(i, o.get("prev_lines", 0)),
                        lines=render_lines(segs[lo:b], max_narr_chars=o.get("max_narr_chars"), start=lo))
            calls.append({"system": v["system"], "user": user, "schema": sch, "think": o.get("think", False),
                          "max_tokens": o.get("max_tokens", 9000)})
        return {"calls": calls}
    if o.get("ref_hints"):
        # CEILING ONLY (uses the reference): a pronoun/description speech tag right after a speech line gets
        # its referent written in ('he [= Varian] managed.') = what a perfect coreference pre-pass would add.
        import re
        from .tags import VERBS
        subj = re.compile(r"^(\s*(?:[Hh]e|[Ss]he|[Tt]hey|I|[Ww]e|[Tt]he \w+(?: \w+)?|[Hh]is \w+|[Hh]er \w+))(\s+(?:"
                          + "|".join(VERBS + ("managed",)) + r")\b)")
        segs2 = []
        for k, s in enumerate(segs):
            m = subj.match(s["text"]) if s["kind"] == "NARRATION" and k and segs[k - 1]["kind"] == "SPEECH" else None
            r = ref_for_segment(i, segs[k - 1]) if m else None
            if r and r["canonical_name"] not in ("Narrator", "Unknown"):
                lab = (labels or {}).get(r["canonical_name"], r["canonical_name"])
                s = dict(s, text=f"{m.group(1)} [= {lab}]{m.group(2)}{s['text'][m.end():]}")
            segs2.append(s)
        segs = segs2
    if o.get("grouped"):
        from .common import render_grouped
        lines = render_grouped(segs)
    elif fixed:
        shown = [(labels or {}).get(fixed[k], fixed[k]) if k in fixed else None for k in range(len(segs))]
        lines = render_lines(segs, labels=shown, max_narr_chars=o.get("max_narr_chars"))
    else:
        lines = render_lines(segs, max_narr_chars=o.get("max_narr_chars"), paragraphs=o.get("paragraphs", False))
    user = fill(v["user"], cast=cb, prev=prev_block(i, o.get("prev_lines", 0)), lines=lines)
    return {"system": v["system"], "user": user, "schema": schema, "think": o.get("think", False),
            "max_tokens": o.get("max_tokens", 9000)}


def speakers_decode(i, data, v, cast=None):
    """`cast` = the cast the request was built with (chain); default = the teacher-forced reference cast."""
    segs = segments(i)
    back = {}
    if v.get("opts", {}).get("short_labels"):
        from .labels import make_labels
        cast = cast or reference_cast(i)
        back = {lab: can for can, lab in make_labels(cast, " ".join(s["text"] for s in segs),
                                                             v["opts"].get("label_unicode", False),
                                                             v["opts"].get("label_count")).items()}
        for m in cast:
            for f in [m["canonical_name"]] + list(m.get("aliases", [])):
                back.setdefault(f, m["canonical_name"])
    fixed = {}
    from .tags import rules_for
    resolve, continuations = rules_for(v.get("opts", {}))
    if v.get("opts", {}).get("prefill_tags") or v.get("opts", {}).get("override_tags"):
        fixed = resolve(segs, cast or reference_cast(i))
    override = bool(v.get("opts", {}).get("override_tags"))  # model answered every line; tagged ones replaced
    out = []
    for k, s in enumerate(segs):
        if s["kind"] != "SPEECH":
            out.append("Narrator")
            continue
        if fixed.get(k) and (override or f"L{k}" not in data):
            out.append(fixed[k])
            continue
        x = data.get(f"L{k}", "Unknown")  # missing = provider did not enforce 'required'
        x = x.get("speaker", "Unknown") if isinstance(x, dict) else x
        out.append(back.get(x, x))
    o = v.get("opts", {})
    if o.get("pronoun_tags"):
        from .tags import pronoun_tags
        for k, n in pronoun_tags(segs, out, cast or reference_cast(i)).items():
            if k not in fixed:
                out[k] = n
    if o.get("continue_tags"):
        for k, j in continuations(segs):  # in order, so chains of continuations propagate
            if out[j] != "Narrator" and k not in fixed:  # a line with its own name tag keeps it
                out[k] = out[j]
    if o.get("scare_quotes"):
        from .tags import scare_quotes
        for k in scare_quotes(segs):
            out[k] = "Narrator"
    return out


QUOTE_TYPES = ("explicit", "anaphoric", "implicit")


def scored_lines(i):
    """Every speech line the reference covers: {L, text, want, type, quote_id}. `type` / `quote_id` exist
    only for a human-labelled book (PDNC): how the text names the speaker - explicit ('said Jane'),
    anaphoric ('he said', 'the old man replied') or implicit (no tag)."""
    out = []
    for k, s in enumerate(segments(i)):
        if s["kind"] != "SPEECH":
            continue
        ref = ref_for_segment(i, s)
        if ref is not None:
            out.append({"L": k, "text": s["text"], "want": ref["canonical_name"], "type": ref.get("quote_type"),
                        "quote_id": ref.get("quote_id")})
    return out


def speakers_score(i, speakers):
    right = total = adj = 0
    errors = []
    quote_right = quote_total = 0
    by_type = {t: [0, 0] for t in QUOTE_TYPES}
    corr = corrections().get(str(i), {})
    for ln in scored_lines(i):
        k, want = ln["L"], ln["want"]
        total += 1
        ok = speakers[k] == want
        right += ok
        adj += speakers[k] == corr.get(str(k), want)
        if want == "Narrator":
            quote_total += 1
            quote_right += ok
        if ln["type"] in by_type:
            by_type[ln["type"]][0] += ok
            by_type[ln["type"]][1] += 1
        if not ok:
            errors.append({"L": k, "text": ln["text"][:90], "got": speakers[k], "want": want,
                           **({"type": ln["type"]} if ln["type"] else {})})
    metrics = {"speaker_acc": round(right / total, 4) if total else None,
               "speaker_acc_adj": round(adj / total, 4) if total else None, "right": right, "total": total,
               "scare_quotes": f"{quote_right}/{quote_total}"}
    if any(n for _, n in by_type.values()):  # per chunk; by_type.py pools the lines of a whole run
        metrics.update({f"acc_{t}": round(r / n, 4) if n else None for t, (r, n) in by_type.items()})
    return metrics, errors


PASSES = {
    "speakers": (speakers_build, speakers_decode, speakers_score),
}
