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
 * The multi-pass chunk extraction for the free cloud models (the PC lab's {@code chains/best7.json}, ported
 * from {@code tools/llm_extraction/chain.py}). Six small requests per chunk instead of gpt-5.4's one:
 * profile &rarr; cast &rarr; (roster merge) &rarr; speakers &rarr; scenes &rarr; sound &rarr; delivery, each
 * pass fed its predecessors' output. The result is the SAME production JSON object
 * ({@code book_profile, cast, scene_breakdown, ner_block}) that {@code ChunkExtractionParser} consumes, so
 * everything downstream of the extraction is unchanged.
 *
 * <p>Differences from the single call, by design: {@code ner_block} has one entry per
 * {@link com.nimbusbg.audiobookcanvas.util.DialogueSplitter} segment (a speech/narration cut of the input
 * lines, every entry a verbatim substring, so span mapping is exact); {@code cast} lists only the people
 * of THIS chunk, alias-cleaned (the app never drops roster people missing from a cast).</p>
 *
 * <p>SYNCHRONOUS: {@link #run} makes up to 12 network calls; must run on a background executor.</p>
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
    }

    static final int PASSES = 6;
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
     * @param languageCode the book's language (a hint for the speech/narration splitter)
     * @param roster       the project's people before this chunk (Narrator / Unknown excluded)
     * @param appCarry     the app's carry state JSON ({@code open_scene}, {@code genre}, ...), may be null
     * @return the production JSON object for this chunk
     * @throws IOException a call failed or a pass gave no JSON twice: the chunk is retried later
     */
    public JsonObject run(String chunkText, String languageCode, List<Person> roster, JsonObject appCarry,
                          Progress progress) throws IOException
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
        return run(segs, inputLines, rost, ChainPasses.profileCarry(appCarry), ChainPasses.openScene(appCarry), progress);
    }

    /** The chain on given segments (package-private for the parity test). {@code roster} is updated in place. */
    JsonObject run(List<ChainSegment> segs, List<String> inputLines, Map<String, JsonObject> roster,
                   JsonObject profileCarry, JsonObject openScene, Progress progress) throws IOException
    {
        JsonObject profile = ChainPasses.profileDecode(call(ChainPasses.profile(segs, profileCarry, prod), progress, 1));
        tick(progress, "profile", 1);
        JsonObject cdata = call(ChainPasses.cast(segs, ChainRoster.rosterText(roster), prod), progress, 2);
        List<JsonObject> cast = ChainPasses.castDecode(cdata, new ArrayList<>(roster.keySet()));
        List<JsonObject> cleaned = ChainRoster.merge(roster, cast);
        List<JsonObject> people = ChainRoster.people(roster);
        tick(progress, "cast", 2);
        List<String> speakers = ChainPasses.speakersDecode(segs, call(ChainPasses.speakers(segs, people), progress, 3), people);
        tick(progress, "speakers", 3);
        String pov = ChainText.string(profile, "narration_pov", "third_person");
        List<JsonObject> scenes = ChainPasses.scenesDecode(segs,
                call(ChainPasses.scenes(segs, speakers, people, openScene, pov), progress, 4));
        tick(progress, "scenes", 4);
        List<JsonArray> cues = ChainPasses.soundDecode(
                call(ChainPasses.sound(inputLines, scenes, ChainText.string(profile, "genre", ""), vocab, prod), progress, 5),
                scenes.size());
        for (int k = 0; k < scenes.size(); k++) { scenes.get(k).add("sound_cues", cues.get(k)); }
        tick(progress, "sound", 5);
        Map<String, JsonObject> delivery = ChainPasses.deliveryDecode(segs, call(ChainPasses.delivery(segs, speakers), progress, 6));
        tick(progress, "delivery", 6);
        return ChainPasses.assemble(segs, inputLines.size(), profile, cleaned, speakers, scenes, delivery);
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
