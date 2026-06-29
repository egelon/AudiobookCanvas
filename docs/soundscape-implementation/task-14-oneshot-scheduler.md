# Task 14 — One-shot scheduler (deterministic)

**Phase:** C · **Depends on:** none · **State:** Open

## Goal
Given a scene's time window, a one-shot frequency, and a seed, compute the exact
playback times (µs) at which one-shot samples fire — **deterministically** (same
inputs → identical output), so a baked render is reproducible. This is the
"randomized one-shots on a bed" trick from the RPG soundscape apps, adapted to a
pre-rendered (non-realtime) pipeline.

## Scope
`data/analysis/OneShotScheduler.java` (pure Java, no Android):
- `long[] schedule(long startUs, long endUs, double frequencyPerMin, long seed)`:
  - Expected count ≈ `frequencyPerMin * durationMinutes`.
  - Place events at pseudo-random times within `[startUs, endUs)` using a seeded
    `java.util.Random(seed)` (NOT `Math.random()` — must be reproducible; note
    `Math.random()` is also banned in this codebase's workflow context).
  - Enforce a **minimum gap** between consecutive events (e.g. ≥ 1.5 s) so they
    don't bunch up / overlap unpleasantly; events sorted ascending.
  - Never place an event so close to `endUs` that it can't play (leave a small
    tail margin).
- Optional: `int[] pickSampleVariants(int variantCount, int eventCount, long seed)`
  for choosing which sample fires each time (also seeded/deterministic).

## RED (`app/src/test/java/.../OneShotSchedulerTest.java`, pure JUnit)
1. **Determinism:** same `(start,end,freq,seed)` → identical `long[]` across calls.
2. **Different seed** → different placement (very high probability; assert not
   equal for two distinct seeds).
3. **Count sanity:** for 60s @ 6/min, count is in a tight band around 6
   (e.g. 4..8 given the min-gap constraint).
4. **In-range & sorted:** all times in `[start, end)`, strictly increasing,
   consecutive gaps ≥ the min gap.
5. **Degenerate:** freq 0 → empty; window shorter than min gap → ≤1 event.
Confirm RED.

## GREEN / REFACTOR
Implement with a seeded `Random`; keep min-gap + tail-margin as named constants.

## Done when
Unit tests green; compile gate green; index row → Closed; handoff log appended
(record min-gap, tail-margin, and the exact count band so task 16's expectations
match).
