"""Writes the v0 variant of every pass except speakers, cut from the PRODUCTION prompt wording."""
import json, os

ROOT = os.path.dirname(os.path.abspath(__file__))
P = open(os.path.join(ROOT, "data", "production_prompt.txt"), encoding="utf-8").read()


def between(start, end):
    a = P.index(start) + len(start)
    return P[a:P.index(end, a)] if end else P[a:]


INTRO = "You are a book-processing extractor. A novel is read one chunk at a time, in order. "
LAYOUT = ("The CURRENT chunk is shown cut into numbered lines (L0, L1, ...) in reading order; each line is marked "
          "(speech) or (narration). ")
profile = between("[book_profile] ", "\n")
cast = between("[cast] ", "\n")
scene_rules = between("that together cover every input line. ", " Number the current-chunk lines")
scene_fields = between("start_line == end_line), ", " and 'sound_cues'.")
cues = between("and 'sound_cues'. ", " Every sound cue 'key' MUST")
emotion = between("'emotion' is a voice-acting direction", "\n")
mood_perf = between("\n'mood' is the single best", "\nAllowed sound_cues keys")

V = {
 "profile": {"note": "baseline: production [book_profile] wording", "opts": {},
             "system": INTRO + "For the CURRENT chunk you do ONE job only: describe the BOOK, as JSON with a single "
                       "section 'book_profile'.\n[book_profile] " + profile,
             "user": "[Carry state]\n{carry}\n[Current chunk]\n{lines}\n[Output]"},
 "cast": {"note": "baseline: production [cast] wording", "opts": {},
          "system": INTRO + "For the CURRENT chunk you do ONE job only: list the people, as JSON with a single section "
                    "'cast'.\n[cast] " + cast,
          "user": "[Current roster]\n{roster}\n[Current chunk]\n{lines}\n[Output]"},
 "delivery": {"note": "baseline: production emotion/mood/performance wording", "opts": {},
              "system": INTRO + "For the CURRENT chunk you do ONE job only: give the voice-acting direction for every "
                        "DIALOGUE line. " + LAYOUT + "Each line also shows, in brackets, who speaks it. Answer for "
                        "each dialogue line listed in the output with 'emotion', 'mood' and 'performance'.\n"
                        "'emotion' is a voice-acting direction" + emotion + "\n'mood' is the single best" + mood_perf,
              "user": "[Current chunk]\n{lines}\n[Output]"},
 "scenes": {"note": "baseline: production scene wording, start lines only", "opts": {},
            "system": INTRO + "For the CURRENT chunk you do ONE job only: split it into SCENES. " + LAYOUT +
                      "Each line also shows, in brackets, who speaks it. Split the chunk into ordered, non-overlapping "
                      "scenes that together cover every line. " + scene_rules + " Give each scene only its "
                      "'start_line' (the number of its FIRST line): a scene runs until the next scene starts, so the "
                      "first scene starts at line 0 and the start lines go up strictly. Each scene also has " +
                      scene_fields + ".",
            "user": "[Cast]\n{cast}\n[Carry state]\n{carry}\n[Current chunk]\n{lines}\n[Output]"},
 "sound": {"note": "baseline: production sound-cue wording + the value ranges gpt-5.4 actually used", "opts": {},
           "system": INTRO + "For the CURRENT chunk you do ONE job only: choose the SOUNDSCAPE (ambience and sound "
                     "effects) for each of its scenes, which are already decided. Give every scene a list of sound cues. "
                     + cues + " 'intensity' and 'prominence' are whole numbers from 1 (faint, in the background) to 10 "
                     "(loud, dominant); 'density_per_min' is how many times per minute the sound is heard (0 for a "
                     "continuous bed). Every sound cue 'key' MUST be chosen ONLY from the allowed vocabulary below.\n"
                     "Allowed sound_cues keys: {vocab}",
           "user": "[Book genre]\n{genre}\n[Scenes]\n{scenes}\n[Output]"},
}
for name, v in V.items():
    os.makedirs(os.path.join(ROOT, "variants", name), exist_ok=True)
    path = os.path.join(ROOT, "variants", name, "v0.json")
    json.dump(v, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(path, len(v["system"]))
