package com.nimbusbg.audiobookcanvas.util;

/**
 * Does the phone's AI chip compute the same model as the processor? The on-device engine asks both the same
 * thing once: to read {@link #TEXT} and say what it expects at the last {@link #PLACES} positions, with the model
 * alone and with each of its add-ons. This class holds the text and the rule. Pure (no Android, no engine).
 *
 * <p>Why it is needed: the chip code is marked experimental upstream, and a wrong answer would not show.
 * The reply's form is forced by a grammar, so a model that computes nonsense still answers valid JSON.</p>
 *
 * <p>Expectations come as {@code LlamaSpike.expectations} gives them: two numbers per position, the most likely
 * next token and the probability of the token that really follows.</p>
 */
public final class ChipTrial
{
    public static final int PLACES = 64;
    /**
     * At least this share of positions must have the same most likely token. The test on the first phone gave 95%, the
     * rest being near ties; a limit close to that would sometimes refuse a good chip, with five readings to pass.
     */
    static final double SAME_SHARE = 0.85;
    /** Below this mean change of the probabilities an add-on is too quiet on this text to be judged. */
    static final double AUDIBLE = 0.01;

    public enum Verdict { SAME, MODEL_DIFFERS, ADD_ON_DIFFERS }

    public static final class Result
    {
        public final Verdict verdict;
        /** Of {@link #PLACES}: the worst reading (the one that failed, when one did). */
        public final int same;
        /** The reading that failed: 0 = the model alone, n = its n-th add-on; -1 when all are the same. */
        public final int reading;

        Result(Verdict verdict, int same, int reading)
        {
            this.verdict = verdict;
            this.same = same;
            this.reading = reading;
        }
    }

    private ChipTrial() { }

    /**
     * {@code processor[0]} / {@code chip[0]} = the model alone, {@code [n]} = with its n-th add-on. An add-on must
     * also be closer to itself on the processor than to the model without it: one the chip ignores is caught.
     */
    public static Result compare(float[][] processor, float[][] chip)
    {
        int worst = PLACES;
        for (int i = 0; i < processor.length; i++)
        {
            int same = same(processor[i], chip[i]);
            boolean fine = same >= SAME_SHARE * PLACES;
            if (fine && i > 0 && distance(processor[i], processor[0]) > AUDIBLE)
            {
                fine = distance(chip[i], processor[i]) < distance(chip[i], processor[0]);
            }
            if (!fine) { return new Result(i == 0 ? Verdict.MODEL_DIFFERS : Verdict.ADD_ON_DIFFERS, same, i); }
            worst = Math.min(worst, same);
        }
        return new Result(Verdict.SAME, worst, -1);
    }

    /** Positions whose most likely next token is the same; 0 when a reading is incomplete or not a number. */
    static int same(float[] a, float[] b)
    {
        if (a == null || b == null || a.length != 2 * PLACES || b.length != 2 * PLACES) { return 0; }
        int same = 0;
        for (int i = 0; i < a.length; i += 2)
        {
            if (Float.isNaN(a[i + 1]) || Float.isNaN(b[i + 1])) { return 0; }
            if (a[i] == b[i]) { same++; }
        }
        return same;
    }

    /** Mean difference of the probabilities given to the tokens that really follow. */
    static double distance(float[] a, float[] b)
    {
        double sum = 0;
        for (int i = 1; i < a.length; i += 2) { sum += Math.abs(a[i] - b[i]); }
        return sum / PLACES;
    }

    /**
     * Made up, about 500 tokens: a short scene in numbered units and the beginning of an analysis in the form of the
     * chain's answers, because that is where the add-ons speak up. Never book text.
     */
    public static final String TEXT = "A scene from a story, cut into numbered units.\n\n"
            + "U000: Rain hammered the slates of the ferry house as Mira pushed the door open.\n"
            + "U001: \"We are closed,\" said the innkeeper without looking up.\n"
            + "U002: She crossed the creaking floor, and her wet boots left a trail behind her.\n"
            + "U003: \"Then why is the lamp still burning?\"\n"
            + "U004: Somewhere upstairs a dog barked twice and fell silent.\n"
            + "U005: The innkeeper put down the glass he had been polishing.\n"
            + "U006: \"Tobias told me you might come,\" he whispered. \"He left this for you.\"\n"
            + "U007: He slid a folded letter across the counter.\n"
            + "U008: Thunder rolled over the river, and the window panes rattled.\n"
            + "U009: \"When did he leave?\" Mira asked.\n"
            + "U010: \"Before the bells. He took the old road to the quarry.\"\n"
            + "U011: She tore the letter open, read two lines and ran back into the storm.\n"
            + "U012: The next morning the quarry lay quiet under a pale sun.\n"
            + "U013: Captain Hale knelt beside the abandoned cart and ran a hand over the broken wheel.\n"
            + "U014: \"Nobody walks away from this,\" he muttered.\n"
            + "U015: A whistle answered him from the far side of the pit.\n\n"
            + "The analysis:\n"
            + "{\"book_profile\":{\"language\":\"en_US\",\"genre\":\"historical mystery\",\"narration_pov\":\"third_person\"},"
            + "\"scenes\":[{\"start_line\":0,\"title\":\"The letter at the ferry house\",\"setting\":\"inn at night, storm\"},"
            + "{\"start_line\":12,\"title\":\"The cart in the quarry\",\"setting\":\"quarry in the morning\"}],"
            + "\"sounds\":[{\"at\":\"U000\",\"key\":\"door\"},{\"at\":\"U002\",\"key\":\"footsteps\"},"
            + "{\"at\":\"U004\",\"key\":\"dog_bark\"},{\"at\":\"U008\",\"key\":\"thunder\"},{\"at\":\"U015\",\"key\":\"whistle\"}]}";
}
