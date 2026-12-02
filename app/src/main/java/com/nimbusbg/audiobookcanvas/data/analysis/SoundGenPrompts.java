package com.nimbusbg.audiobookcanvas.data.analysis;

import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Text prompts for the on-device sound generator: one English phrase per {@link SemanticVocabulary}
 * key, wrapped in a bed or a one-shot template.
 *
 * <p><b>How to write a phrase.</b> The generator drops parts of a long prompt that names several
 * things (in a test, "rumble" swallowed "wind" and "sand"). So a phrase is short, names ONE sound,
 * and says what you hear rather than what the scene means. It carries no loudness word and no role
 * word ("soft", "loud", "ambience", "single"…): {@link #build} adds those. It never says "music" —
 * the bed template asks for "no music", and the mood keys are ambient drones or textures instead.
 * A key whose phrase asks for human voices belongs in {@link #VOCAL_BEDS}.
 * The generator takes every word literally, so a sound that is not a voice is never described with
 * a voice word ("howling wind", "roaring fire", "wailing siren", "mournful"): it comes out as
 * gliding, voice-like tones. Say what the sound is made of instead ("gusting wind", "flames
 * crackling"). Name the sound's source, not the trade or the place around it, when the place brings
 * sounds the bed must not have ("blacksmith" brings anvil ringing; the forge bed is its fire).
 * No brand, franchise or product names.</p>
 *
 * <p><b>Changing a phrase or a template changes what gets generated</b>, so bump the {@code pN}
 * suffix of {@link SoundGenKeys#GENERATOR_ID} in the same change; sounds made from the old wording
 * are then regenerated. Pure: no Android or Room calls.</p>
 */
public final class SoundGenPrompts {

    private SoundGenPrompts() {
        // no instances
    }

    /** Loudness word per tier (index {@code tier - 1}). A one-shot's top tier is "loud". */
    private static final String[] BED_LEVEL = {"soft", "moderate", "intense"};
    private static final String[] ONESHOT_LEVEL = {"soft", "moderate", "loud"};

    /**
     * The loudness word a prompt uses for {@code tier} of {@code role} (soft / moderate / intense; a
     * one-shot's top tier is "loud"), for naming a sound to the user the way its prompt does. Tiers
     * outside 1–3 are clamped; any role but {@link SoundGenKeys#ROLE_ONESHOT} reads as a bed.
     */
    public static String levelWord(String role, int tier) {
        int level = Math.max(1, Math.min(3, tier)) - 1;
        return (SoundGenKeys.ROLE_ONESHOT.equals(role) ? ONESHOT_LEVEL : BED_LEVEL)[level];
    }

    /**
     * Keys whose PHRASE asks for human voices. What a bed must keep out is foreground speech and
     * music under the narration, not people: a crowd or a market IS voices, so for these keys the
     * bed template asks for "no clear speech" where every other bed asks for "no voices".
     * One-shot prompts do not use this set.
     *
     * <p>Membership follows the phrase, not the place. A setting whose phrase names no people
     * (harbor: lapping water; temple: stone reverberation; battle_distant: clashing steel) is NOT
     * here and keeps "no voices". If a phrase gains or loses its people, move the key too.</p>
     */
    static final Set<String> VOCAL_BEDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            // People & settlement: the phrase is a crowd, chatter, whispering or children
            "crowd_murmur", "festive_crowd", "market", "whispers", "children_play", "encampment",
            "plaza",
            // People events and combat that are a voice themselves
            "cheer", "scream", "laughter", "sobbing", "commotion", "battle_cry")));

    /** Semantic key → phrase. Exactly the {@link SemanticVocabulary} keys; unmodifiable. */
    static final Map<String, String> PHRASES;

    static {
        Map<String, String> m = new HashMap<>();

        // Weather & sky
        m.put("rain", "rain falling");
        m.put("storm", "rainstorm, gusting wind");
        m.put("thunder", "thunder rumbling");
        m.put("wind", "wind blowing");
        m.put("wind_gust", "gust of wind");
        m.put("snowfall", "snow falling, muffled winter air");
        m.put("blizzard", "blizzard, gusting wind and blowing snow");
        m.put("hail", "hailstones pelting the ground");
        m.put("sandstorm", "sandstorm wind, blowing sand");
        m.put("earthquake", "earthquake ground rumble");
        m.put("avalanche", "avalanche of rushing snow");

        // Fire
        m.put("fire", "fire crackling");
        m.put("forge", "forge fire, bellows and crackling coals");
        m.put("wildfire", "wildfire, flames crackling and rushing");
        m.put("sizzle", "sizzling on a hot pan");

        // Water
        m.put("ocean", "ocean waves on a shore");
        m.put("river", "river water flowing");
        m.put("waterfall", "waterfall cascading");
        m.put("dripping", "water dripping");
        m.put("underwater", "underwater, muffled bubbles");
        m.put("splash", "water splash");
        m.put("pouring", "liquid pouring into a cup");
        m.put("bubbling", "liquid bubbling");
        m.put("rapids", "whitewater rapids rushing");
        m.put("rain_on_window", "rain pattering on a window");
        m.put("foghorn", "foghorn blast");

        // Terrain
        m.put("forest", "forest, leaves rustling");
        m.put("jungle", "tropical jungle wildlife");
        m.put("meadow", "meadow breeze through tall grass");
        m.put("desert", "open desert wind over dunes, blowing sand hiss");
        m.put("swamp", "swamp, insects buzzing over still water");
        m.put("cave", "cave, echoing water drips");
        m.put("mine", "mine tunnel, distant pickaxe strikes");
        m.put("garden", "garden, birds chirping");
        m.put("mountain", "high mountain wind");
        m.put("volcano", "volcano lava rumbling");
        m.put("ruins", "wind through hollow stone ruins");

        // Time/wildlife
        m.put("night_wildlife", "night crickets chirping");
        m.put("birdsong", "birds singing");
        m.put("insects", "insects buzzing");
        m.put("frogs", "frogs croaking");
        m.put("distant_howls", "distant wolves howling");
        m.put("cicadas", "cicadas buzzing");
        m.put("wind_chimes", "wind chimes tinkling");

        // Fauna
        m.put("bird_call", "bird call");
        m.put("dog_bark", "dog bark");
        m.put("beast_howl", "wolf howl");
        m.put("livestock", "cows and sheep calling");
        m.put("mount", "horse hooves trotting");
        m.put("wings", "wings flapping");
        m.put("snake_hiss", "snake hiss");
        m.put("cat", "cat meow");
        m.put("rooster", "rooster crow");
        m.put("owl_hoot", "owl hoot");
        m.put("horse_whinny", "horse whinny");

        // Creatures
        m.put("creature_roar", "monster roar");
        m.put("creature_screech", "monster screech");
        m.put("creature_growl", "monster growl");
        m.put("creature_footfall", "giant creature footstep thud");
        m.put("creature_hiss", "reptilian monster hiss");
        m.put("swarm", "swarm of buzzing insects");

        // People & settlement
        m.put("crowd_murmur", "crowd murmur, indistinct chatter");
        m.put("festive_crowd", "festival crowd celebrating");
        m.put("market", "outdoor market crowd, vendors calling");
        m.put("battle_distant", "distant battle, far-off clashing steel");
        m.put("whispers", "people whispering");
        m.put("interior_room", "indoor room tone");
        m.put("children_play", "children playing outdoors");
        m.put("temple", "stone temple hall, echoing reverberation");
        m.put("harbor", "harbor, water lapping against boats");
        m.put("encampment", "camp, crackling campfire and distant chatter");
        m.put("throne_room", "vast stone hall, echoing room tone");
        m.put("library", "library room, pages turning");
        m.put("dungeon_cell", "stone dungeon, dripping and distant chains");
        m.put("plaza", "town square, people passing by");

        // People events
        m.put("cheer", "crowd cheer");
        m.put("gasp", "person gasping");
        m.put("footsteps", "footsteps");
        m.put("scream", "scream");
        m.put("laughter", "people laughing");
        m.put("knock", "knock on a wooden door");
        m.put("applause", "applause");
        m.put("sobbing", "person sobbing");
        m.put("commotion", "crowd commotion, shouting");
        m.put("whistle", "human whistle");

        // Combat
        m.put("melee_hit", "weapon strike impact");
        m.put("projectile", "projectile whizzing past");
        m.put("explosion", "explosion");
        m.put("impact", "impact thud");
        m.put("battle_cry", "battle cry shout");
        m.put("armor_clank", "metal armor clanking");
        m.put("whip_crack", "whip crack");
        m.put("blade_draw", "sword drawn from a scabbard");
        m.put("shield_block", "blow striking a shield");
        m.put("cannon_fire", "cannon firing");
        m.put("siege", "siege, boulders smashing stone walls");

        // Magic/tech beds
        m.put("arcane_hum", "mystical energy hum");
        m.put("machine_hum", "machinery hum");
        m.put("radio_static", "radio static");
        m.put("portal", "energy portal swirling");
        m.put("reactor", "reactor core throbbing hum");

        // Magic/tech events
        m.put("energy_zap", "electric energy zap");
        m.put("whoosh", "whoosh");
        m.put("electronic_beep", "electronic beep");
        m.put("magic_shimmer", "magical sparkle shimmer");
        m.put("teleport", "teleport warp whoosh");
        m.put("scanner_ping", "electronic scanner ping");

        // Structures/objects
        m.put("door", "door opening");
        m.put("bells", "bells ringing");
        m.put("chains", "metal chains rattling");
        m.put("glass_break", "glass shattering");
        m.put("creaking", "wood creaking");
        m.put("collapse", "building collapse, falling rubble");
        m.put("coins", "coins jingling");
        m.put("page_turn", "paper page turning");
        m.put("fabric_rustle", "fabric rustling");
        m.put("metal_clang", "metal clang");
        m.put("writing", "pen scratching on paper");
        m.put("lock", "key turning in a lock");
        m.put("gears", "mechanical gears turning");
        m.put("wood_chop", "axe chopping wood");
        m.put("clatter", "objects clattering to the floor");

        // Vehicles
        m.put("vehicle_engine", "vehicle engine running");
        m.put("vehicle_pass", "vehicle passing by");
        m.put("train", "train rolling on tracks");
        m.put("sailing_ship", "wooden sailing ship creaking at sea");
        m.put("cart", "wooden cart wheels on a road");
        m.put("rowboat", "oars rowing through water");
        m.put("airship", "airship propeller drone");
        m.put("steam_hiss", "steam hissing");

        // Alarms
        m.put("alarm", "alarm sounding");
        m.put("horn", "horn blast");
        m.put("siren", "emergency siren, rising and falling tone");

        // Mood beds: an ambient drone or texture, never a tune.
        m.put("dread", "dark ominous ambient drone");
        m.put("tension", "tense pulsing ambient drone");
        m.put("eerie", "eerie hollow ambient texture");
        m.put("wonder", "shimmering airy ambient texture");
        m.put("serene", "warm peaceful ambient texture");
        m.put("melancholy", "somber hollow ambient drone");
        m.put("triumphant", "bright uplifting ambient drone");
        m.put("romance", "warm tender ambient texture");
        m.put("mystery", "murky mysterious ambient drone");
        m.put("hope", "luminous hopeful ambient texture");

        // Body/intimacy
        m.put("heartbeat", "heartbeat");
        m.put("breathing", "person breathing");
        m.put("clock_tick", "clock ticking");
        m.put("footsteps_run", "running footsteps");
        m.put("sigh", "person sighing");
        m.put("panting", "person panting");
        m.put("snoring", "person snoring");

        PHRASES = Collections.unmodifiableMap(m);
    }

    /**
     * @return the phrase for a {@link SemanticVocabulary} key
     * @throws IllegalArgumentException if {@code semanticKey} is not in the vocabulary — a key is
     *                                  never turned into a prompt by guessing
     */
    public static String phrase(String semanticKey) {
        String phrase = PHRASES.get(semanticKey);
        if (phrase == null) {
            throw new IllegalArgumentException("No sound prompt for key: " + semanticKey);
        }
        return phrase;
    }

    /**
     * Builds the generator prompt for one cue.
     *
     * <ul>
     *   <li>Bed: {@code "<soft|moderate|intense> <phrase>, continuous ambience, no music, no voices"};
     *       for a {@link #VOCAL_BEDS} key the ending is {@code "no clear speech"} instead of
     *       {@code "no voices"}</li>
     *   <li>One-shot: {@code "single short <soft|moderate|loud> <phrase> sound effect, isolated"}</li>
     * </ul>
     * A non-blank {@code genre} is appended as {@code ", <genre>"}.
     *
     * @param role  {@link SoundGenKeys#ROLE_BED} or {@link SoundGenKeys#ROLE_ONESHOT}
     * @param tier  {@link SoundGenKeys#tier}; values outside 1–3 are clamped
     * @param genre the book's genre, or null/blank for none
     * @throws IllegalArgumentException for an unknown role or key
     */
    public static String build(String role, String semanticKey, int tier, @Nullable String genre) {
        String phrase = phrase(semanticKey);
        int level = Math.max(1, Math.min(3, tier)) - 1;
        String prompt;
        if (SoundGenKeys.ROLE_BED.equals(role)) {
            prompt = BED_LEVEL[level] + " " + phrase + ", continuous ambience, no music, "
                    + (VOCAL_BEDS.contains(semanticKey) ? "no clear speech" : "no voices");
        } else if (SoundGenKeys.ROLE_ONESHOT.equals(role)) {
            prompt = "single short " + ONESHOT_LEVEL[level] + " " + phrase + " sound effect, isolated";
        } else {
            throw new IllegalArgumentException("Unknown sound role: " + role);
        }
        String trimmedGenre = genre == null ? "" : genre.trim();
        return trimmedGenre.isEmpty() ? prompt : prompt + ", " + trimmedGenre;
    }
}
