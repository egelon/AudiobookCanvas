# Judge brief (same for every comparison)

You judge one A/B experiment on ONE pass of a multi-pass extraction pipeline that runs a small local
model (Gemma-4-E4B, 4-bit) on chunks of a novel. Its target is gpt-5.4's output for the same chunks (the
"reference"), as stored by the app. The reference is usually right but NOT always: gpt-5.4 also errs.

You get a packet file (path in your task) with, for variant A and variant B: the exact prompt (system +
user template + options), metrics over 5 seeds x 3 chunks, and the errors/outputs; plus the reference. The
raw runs (full prompt actually sent, raw reply) are JSON files under the run folders named in the packet;
the novel's text is in each run's `raw.user`. Read them whenever the packet is not enough to decide.

Do this:
1. Decide whether B is better, worse or no different from A for THIS pass's job, as used by the app.
   Treat differences inside run-to-run noise as "no different": for the speaker pass a single 5-seed
   batch moves by up to ~6 points overall (and ~12 on one chunk) with NO prompt change.
2. Adjudicate the errors against the book text: for the disputed items, is the model wrong or is the
   reference wrong? Report how many "errors" are actually reference mistakes or genuinely ambiguous.
3. Name the dominant REMAINING error types in B (with 2-3 concrete examples each: line id, text, got/want)
   — the next experiment will target the biggest one.
4. Flag any regression B introduces, even if the headline metric improved, and anything that would make
   the result fail to transfer to a phone (very long outputs, reliance on thinking, etc.).

Reply in under 400 words:
VERDICT: B better | B worse | no clear difference   (confidence: low/medium/high)
EVIDENCE: ...
REFERENCE MISTAKES: n of m disputed items, examples
REMAINING ERROR TYPES (B): ranked
REGRESSIONS / TRANSFER RISKS: ...
