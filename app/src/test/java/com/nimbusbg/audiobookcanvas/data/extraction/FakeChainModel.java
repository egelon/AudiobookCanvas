package com.nimbusbg.audiobookcanvas.data.extraction;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A model for chain tests: schema-valid fixed replies, every request recorded, and a context window the
 * chain has to plan for (0 = none, like the cloud models). The scenes pass answers {@code sceneCount}
 * scenes spread evenly over the chunk's segments, described "place0", "place1", ...; the sound pass gives
 * scene "placeN" the place bed {@code SemanticVocabulary.KEYS.get(N)}, so a test can tell whose cues
 * landed where however the scenes were batched and renumbered.
 */
public final class FakeChainModel implements LlmClient
{
    /** One request as the chain sent it. */
    public static final class Sent
    {
        public final String name;
        public final String system;
        public final String user;
        public final JsonObject schema;

        Sent(String name, String system, String user, JsonObject schema)
        {
            this.name = name;
            this.system = system;
            this.user = user;
            this.schema = schema;
        }

        /** How many scenes a sound request asks (its schema's top-level properties). */
        public int scenesAsked()
        {
            return schema.getAsJsonObject("properties").size();
        }

        /** What the chain has to plan for this sound request: prompt plus reply. */
        public int soundRequestTokens()
        {
            return ChainBudget.soundRequestTokens(system, user, scenesAsked());
        }
    }

    private static final Pattern SCENE = Pattern.compile("\\[scene_(\\d+)\\] place(\\d+) ");

    public final List<Sent> sent = new ArrayList<>();
    private final int window;
    private final int sceneCount;

    public FakeChainModel(int window, int sceneCount)
    {
        this.window = window;
        this.sceneCount = sceneCount;
    }

    @Override
    public int contextTokens()
    {
        return window;
    }

    public List<Sent> sent(String name)
    {
        List<Sent> out = new ArrayList<>();
        for (Sent s : sent) { if (s.name.equals(name)) { out.add(s); } }
        return out;
    }

    /** The place bed the sound pass gives the scene described "place<n>". */
    public static String bedOf(int n)
    {
        return SemanticVocabulary.KEYS.get(n);
    }

    /** The scenes pass's reply for a chunk of {@code segments} segments. */
    public static JsonObject scenesReply(int segments, int sceneCount)
    {
        JsonArray scenes = new JsonArray();
        for (int k = 0; k < sceneCount; k++)
        {
            JsonObject s = new JsonObject();
            s.addProperty("start_line", k * (segments / sceneCount));
            s.addProperty("description", "place" + k);
            s.addProperty("valence", -0.2);
            s.addProperty("arousal", 0.4);
            s.add("participants", new JsonArray());
            s.addProperty("open_at_end", false);
            scenes.add(s);
        }
        JsonObject reply = new JsonObject();
        reply.add("scenes", scenes);
        return reply;
    }

    @Override
    public JsonObject call(String name, String system, String user, JsonObject schema, int seed, int maxTokens)
    {
        sent.add(new Sent(name, system, user, schema));
        JsonObject props = schema.getAsJsonObject("properties");
        JsonObject reply = new JsonObject();
        switch (name)
        {
            case "profile":
                return JsonParser.parseString("{\"book_profile\":{\"language\":\"en_US\",\"title\":\"T\",\"author\":\"A\","
                        + "\"genre\":\"fantasy\",\"genre_confidence\":0.5,\"genre_reasoning\":\"r\","
                        + "\"narration_pov\":\"third_person\"}}").getAsJsonObject();
            case "cast":
                reply.add("cast", new JsonArray());
                return reply;
            case "speakers":
                for (String k : props.keySet()) { reply.addProperty(k, "Unknown"); }
                return reply;
            case "scenes":
                int segments = props.getAsJsonObject("scenes").getAsJsonObject("items").getAsJsonObject("properties")
                        .getAsJsonObject("start_line").getAsJsonArray("enum").size();
                return scenesReply(segments, sceneCount);
            case "sound":
                Matcher m = SCENE.matcher(user);
                while (m.find())
                {
                    reply.add("scene_" + m.group(1), JsonParser.parseString("{\"place_bed\":{\"key\":\""
                            + bedOf(Integer.parseInt(m.group(2))) + "\",\"intensity\":3,\"prominence\":4,"
                            + "\"distance\":\"far\"},\"extra_bed\":[],\"mood\":\"none\",\"oneshots\":[]}"));
                }
                return reply;
            default:
                for (String k : props.keySet())
                {
                    reply.add(k, JsonParser.parseString("{\"emotion\":\"wary\",\"mood\":\"stern\"}"));
                }
                return reply;
        }
    }
}
