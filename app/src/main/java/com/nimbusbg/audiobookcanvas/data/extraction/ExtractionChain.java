package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.network.ChunkExtractionResponseSchema;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The multi-pass chunk extraction for the free cloud models and the on-device one (the PC lab's
 * {@code chains/best9.json}, on-device {@code best9_local.json}, ported from {@code tools/llm_extraction/chain.py}).
 * Seven small requests per chunk instead of gpt-6.2-sol's one: profile &rarr; cast &rarr; (roster merge) &rarr;
 * speakers &rarr; scenes &rarr; sound &rarr; delivery, each pass fed its predecessors' output, then the sound-timing
 * pass on the assembled scenes ({@link ChainTiming}: where each scene's sounds are heard; best-effort). The result is the SAME production JSON object
 * ({@code book_profile, cast, scene_breakdown, ner_block}) that {@code ChunkExtractionParser} consumes, so
 * everything downstream of the extraction is unchanged.
 *
 * <p>Differences from the single call, by design: {@code ner_block} has one entry per
 * {@link com.nimbusbg.audiobookcanvas.util.DialogueSplitter} segment (a speech/narration cut of the input
 * lines, every entry a verbatim substring, so span mapping is exact); {@code cast} lists only the people
 * of THIS chunk, alias-cleaned (the app never drops roster people missing from a cast).</p>
 *
 * <p>For a model with a context window (the on-device one) the sound pass is checked against it before
 * it is sent, and split when it does not fit: see {@link #soundCues}.</p>
 *
 * <p>SYNCHRONOUS: {@link #run} makes up to 14 model calls (seven passes, a second seed each), more when the
 * sound pass is split; must run on a background executor.</p>
 */
public final class ExtractionChain
{
    /** One roster person as the app stores it. */
    public static final class Person
    {
        public final String name;
        public final List<String> aliases;
        public final String gender;
        public final String age;

        public Person(String name, List<String> aliases, String gender, String age)
        {
            this.name = name;
            this.aliases = aliases == null ? new ArrayList<>() : aliases;
            this.gender = gender == null || gender.trim().isEmpty() ? "unknown" : gender;
            this.age = age == null || age.trim().isEmpty() ? "unknown" : age;
        }
    }

    /** Step progress for the UI ("step 3 of 6"): before and after each pass. */
    public interface Progress
    {
        void onPass(String pass, int done, int total);

        /** A pass is about to send its request (1-based index). */
        default void onPassStart(String pass, int index, int total) { }

        /** Something worth a log line happened inside a pass (e.g. a request did not fit the model's window). */
        default void onNote(String note) { }
    }

    static final int PASSES = 7;
    private static final int SEED = 1;

    private final LlmClient client;
    private final List<String> vocab;
    private final JsonObject prod;

    public ExtractionChain(LlmClient client, List<String> vocab)
    {
        this.client = client;
        this.vocab = vocab;
        JsonObject wrapped = JsonParser.parseString(new ChunkExtractionResponseSchema().getSchema()).getAsJsonObject();
        this.prod = wrapped.has("schema") ? wrapped.getAsJsonObject("schema") : wrapped;
    }

    /**
     * Extracts one chunk.
     *
     * @param chunkText    the chunk's exact text (lines joined by "\n")
     * @param paragraphStarts where the chunk's paragraphs start (offsets in {@code chunkText}), or null when
     *                     not known. With them, the cast and the speakers pass read the chunk paragraph by
     *                     paragraph (an empty line between two); every other pass, and the chain's output,
     *                     is on the chunk's own segments either way
     * @param languageCode the book's language (a hint for the speech/narration splitter)
     * @param roster       the project's people before this chunk (Narrator / Unknown excluded)
     * @param appCarry     the app's carry state JSON ({@code open_scene}, {@code genre}, ...), may be null
     * @return the production JSON object for this chunk
     * @throws IOException a call failed or a pass gave no JSON twice: the chunk is retried later
     */
    public JsonObject run(String chunkText, int[] paragraphStarts, String languageCode, List<Person> roster,
                          JsonObject appCarry, Progress progress) throws IOException
    {
        List<ChainSegment> segs = ChainSegment.of(chunkText, languageCode);
        List<String> inputLines = Arrays.asList(chunkText.split("\n", -1));
        Map<String, JsonObject> rost = ChainRoster.newRoster();
        for (Person p : roster)
        {
            if (p.name == null || p.name.trim().isEmpty()) { continue; }
            JsonObject o = new JsonObject();
            o.addProperty("canonical_name", p.name);
            o.add("aliases", ChainText.array(p.aliases));
            o.addProperty("gender", p.gender);
            o.addProperty("age", p.age);
            rost.put(p.name, o);
        }
        return run(segs, paragraphStarts, inputLines, rost, ChainPasses.profileCarry(appCarry),
                ChainPasses.openScene(appCarry), progress);
    }

    /** {@link #run(String, int[], String, List, JsonObject, Progress)} on a chunk whose paragraphs are not known. */
    public JsonObject run(String chunkText, String languageCode, List<Person> roster, JsonObject appCarry,
                          Progress progress) throws IOException
    {
        return run(chunkText, null, languageCode, roster, appCarry, progress);
    }

    /** The chain on given segments (package-private for the parity test). {@code roster} is updated in place. */
    JsonObject run(List<ChainSegment> segs, int[] paragraphStarts, List<String> inputLines, Map<String, JsonObject> roster,
                   JsonObject profileCarry, JsonObject openScene, Progress progress) throws IOException
    {
        JsonObject profile = ChainPasses.profileDecode(call(ChainPasses.profile(segs, profileCarry, prod), progress, 1));
        tick(progress, "profile", 1);
        boolean paragraphs = paragraphStarts != null;
        List<ChainSegment> read = paragraphs ? ChainSegment.inParagraphs(segs, paragraphStarts) : segs;
        JsonObject cdata = call(ChainPasses.cast(read, ChainRoster.rosterText(roster), prod), progress, 2);
        List<JsonObject> cast = ChainPasses.castDecode(cdata, new ArrayList<>(roster.keySet()));
        List<JsonObject> cleaned = ChainRoster.merge(roster, cast);
        List<JsonObject> people = ChainRoster.people(roster);
        tick(progress, "cast", 2);
        List<String> speakers = ChainPasses.speakersDecode(read,
                call(ChainPasses.speakers(read, people, paragraphs), progress, 3), people);
        if (paragraphs) { speakers = ChainSegment.speakersOnto(segs, read, speakers); }
        tick(progress, "speakers", 3);
        String pov = ChainText.string(profile, "narration_pov", "third_person");
        List<JsonObject> scenes = ChainPasses.scenesDecode(segs,
                call(ChainPasses.scenes(segs, speakers, people, openScene, pov), progress, 4));
        tick(progress, "scenes", 4);
        List<JsonArray> cues = soundCues(inputLines, scenes, ChainText.string(profile, "genre", ""), progress);
        for (int k = 0; k < scenes.size(); k++) { scenes.get(k).add("sound_cues", cues.get(k)); }
        tick(progress, "sound", 5);
        Map<String, JsonObject> delivery = ChainPasses.deliveryDecode(segs, call(ChainPasses.delivery(segs, speakers), progress, 6));
        tick(progress, "delivery", 6);
        JsonObject out = ChainPasses.assemble(segs, inputLines.size(), profile, cleaned, speakers, scenes, delivery);
        timing(segs, inputLines, out, progress);
        tick(progress, "timing", 7);
        return out;
    }

    /**
     * Pass 7, on the scenes the app stores ({@code scene_breakdown}): when each sound is heard ({@link ChainTiming}),
     * written into each scene's {@code sound_cues}. Best-effort: a pass that fails in any way (no usable JSON, a
     * transport error, a request over the model's window) leaves the chunk's cues as the sound pass gave them,
     * untimed, and never fails the chunk (on the phone a chunk retry costs about 20 minutes). A Stop during it
     * ends the chain right after, and its result is dropped by the stopped caller as for any other pass.
     */
    /**
     * The sound-timing pass alone, on production JSON made elsewhere (the OpenAI provider's single extraction
     * call): {@code out}'s scenes' {@code sound_cues} get their anchors in place, exactly as pass 7 of
     * {@link #run} does (the same segments, units, request and decode). A failure leaves them untimed.
     */
    public void addTiming(String chunkText, String languageCode, JsonObject out, Progress progress)
    {
        timing(ChainSegment.of(chunkText, languageCode), Arrays.asList(chunkText.split("\n", -1)), out, progress);
    }

    private void timing(List<ChainSegment> segs, List<String> inputLines, JsonObject out, Progress progress)
    {
        JsonArray sb = out.getAsJsonArray("scene_breakdown");
        if (sb == null || sb.size() == 0) { return; }
        List<JsonObject> scenes = new ArrayList<>();
        for (JsonElement e : sb) { scenes.add(e.getAsJsonObject()); }
        try
        {
            List<ChainUnits.Unit> units = ChainUnits.of(String.join("\n", inputLines), segs);
            ChainPasses.Req req = ChainTiming.build(units, scenes, vocab);
            int window = client.contextTokens();
            int need = window > 0 ? ChainBudget.promptTokens(req.system, req.user) + req.maxTokens : 0;
            if (!ChainBudget.fits(need, window))
            {
                note(progress, "timing pass: needs about " + need + " tokens, the model reads " + window
                        + ": not sent, the chunk's sounds stay untimed");
                return;
            }
            JsonObject data = call(req, progress, 7);
            ChainTiming.toCues(scenes, ChainTiming.decode(data, units, scenes, client.onDevice()), units);
        }
        catch (IOException | RuntimeException e)
        {
            note(progress, "timing pass failed, the chunk's sounds stay untimed: " + e);
        }
    }

    /**
     * The sound pass: the lab's ONE request for all scenes, unless the model has a context window
     * ({@link LlmClient#contextTokens}) and that request, with room for its reply, does not fit it
     * ({@link ChainBudget}, checked before anything is sent). The request gives every scene the whole
     * input lines it touches, so scenes that start inside one line each bring that line along (finding F9:
     * a one-line chunk, about eight scenes, 15,027 prompt tokens in a 16,384 window).
     *
     * <p>Over the window, in this order: (1) only the scenes {@link ChainPasses#assemble} keeps are asked
     * (it drops the cues of a scene folded into an earlier one, and the kept scenes share no line);
     * (2) these go out in consecutive batches that fit, each the same request on fewer scenes; (3) a
     * scene that does not fit even alone is not sent and gets no sounds. A request that fits is never
     * changed, so it stays byte-identical with the lab's.</p>
     */
    private List<JsonArray> soundCues(List<String> inputLines, List<JsonObject> scenes, String genre, Progress progress)
            throws IOException
    {
        int window = client.contextTokens();
        ChainPasses.Req all = ChainPasses.sound(inputLines, scenes, genre, vocab, prod);
        int need = window > 0 ? soundTokens(all, scenes.size()) : 0;
        if (ChainBudget.fits(need, window))
        {
            return ChainPasses.soundDecode(call(all, progress, 5), scenes.size());
        }
        List<Integer> kept = ChainPasses.keptScenes(scenes);
        note(progress, "sound pass: " + scenes.size() + " scenes need about " + need + " tokens, the model reads "
                + window + ": asking the " + kept.size() + " scene(s) the app keeps, in requests that fit");
        List<JsonArray> out = new ArrayList<>();
        for (int k = 0; k < scenes.size(); k++) { out.add(new JsonArray()); }
        int from = 0;
        while (from < kept.size())
        {
            int to = from + 1;
            ChainPasses.Req batch = soundOf(inputLines, scenes, kept, from, to, genre);
            if (!ChainBudget.fits(soundTokens(batch, 1), window))
            {
                note(progress, "sound pass: scene " + (kept.get(from) + 1) + " alone needs about " + soundTokens(batch, 1)
                        + " tokens, the model reads " + window + ": not sent, the scene gets no sounds");
                from = to;
                continue;
            }
            while (to < kept.size())
            {
                ChainPasses.Req more = soundOf(inputLines, scenes, kept, from, to + 1, genre);
                if (!ChainBudget.fits(soundTokens(more, to + 1 - from), window)) { break; }
                batch = more;
                to++;
            }
            List<JsonArray> cues = ChainPasses.soundDecode(call(batch, progress, 5), to - from);
            for (int k = from; k < to; k++) { out.set(kept.get(k), cues.get(k - from)); }
            from = to;
        }
        return out;
    }

    /** The sound request for the kept scenes {@code from} (inclusive) to {@code to} (exclusive). */
    private ChainPasses.Req soundOf(List<String> inputLines, List<JsonObject> scenes, List<Integer> kept, int from, int to,
                                    String genre)
    {
        List<JsonObject> part = new ArrayList<>();
        for (int k = from; k < to; k++) { part.add(scenes.get(kept.get(k))); }
        return ChainPasses.sound(inputLines, part, genre, vocab, prod);
    }

    private static int soundTokens(ChainPasses.Req r, int sceneCount)
    {
        return ChainBudget.soundRequestTokens(r.system, r.user, sceneCount);
    }

    private static void note(Progress p, String note)
    {
        if (p != null) { p.onNote(note); }
    }

    private static void tick(Progress p, String pass, int done)
    {
        if (p != null) { p.onPass(pass, done, PASSES); }
    }

    /** One pass: a second seed when the first reply is not usable JSON; a pass with nothing to ask is skipped. */
    private JsonObject call(ChainPasses.Req r, Progress progress, int index) throws IOException
    {
        if (progress != null) { progress.onPassStart(r.name, index, PASSES); }
        JsonElement props = r.schema.get("properties");
        if (props != null && props.isJsonObject() && props.getAsJsonObject().size() == 0)
        {
            return new JsonObject();   // e.g. no speech lines: no request
        }
        for (int seed : new int[]{SEED, SEED + 100})
        {
            JsonObject data = client.call(r.name, r.system, r.user, r.schema, seed, r.maxTokens);
            if (data != null) { return data; }
        }
        throw new IOException(r.name + " pass: no JSON from the model");
    }
}
