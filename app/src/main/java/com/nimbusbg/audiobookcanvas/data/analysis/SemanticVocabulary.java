package com.nimbusbg.audiobookcanvas.data.analysis;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Controlled vocabulary of genre-neutral semantic sound-cue keys.
 *
 * <p>This is the fixed set of 150 keys the LLM is allowed to pick from when tagging a scene with
 * sound cues. It is a pure constant holder with no Android/Room dependencies so it can be
 * unit-tested in isolation.</p>
 */
public final class SemanticVocabulary {

    private SemanticVocabulary() {
        // no instances
    }

    /** The 150 controlled sound-cue keys, in canonical order. Unmodifiable. */
    public static final List<String> KEYS = Collections.unmodifiableList(Arrays.asList(
            // Weather & sky (11)
            "rain", "storm", "thunder", "wind", "wind_gust", "snowfall", "blizzard", "hail",
            "sandstorm", "earthquake", "avalanche",
            // Fire (4)
            "fire", "forge", "wildfire", "sizzle",
            // Water (11)
            "ocean", "river", "waterfall", "dripping", "underwater", "splash", "pouring",
            "bubbling", "rapids", "rain_on_window", "foghorn",
            // Terrain (11)
            "forest", "jungle", "meadow", "desert", "swamp", "cave", "mine", "garden",
            "mountain", "volcano", "ruins",
            // Time/wildlife (7)
            "night_wildlife", "birdsong", "insects", "frogs", "distant_howls", "cicadas",
            "wind_chimes",
            // Fauna (11)
            "bird_call", "dog_bark", "beast_howl", "livestock", "mount", "wings", "snake_hiss",
            "cat", "rooster", "owl_hoot", "horse_whinny",
            // Creatures (6)
            "creature_roar", "creature_screech", "creature_growl", "creature_footfall",
            "creature_hiss", "swarm",
            // People & settlement (14)
            "crowd_murmur", "festive_crowd", "market", "battle_distant", "whispers",
            "interior_room", "children_play", "temple", "harbor", "encampment", "throne_room",
            "library", "dungeon_cell", "plaza",
            // People events (10)
            "cheer", "gasp", "footsteps", "scream", "laughter", "knock", "applause", "sobbing",
            "commotion", "whistle",
            // Combat (11)
            "melee_hit", "projectile", "explosion", "impact", "battle_cry", "armor_clank",
            "whip_crack", "blade_draw", "shield_block", "cannon_fire", "siege",
            // Magic/tech beds (5)
            "arcane_hum", "machine_hum", "radio_static", "portal", "reactor",
            // Magic/tech events (6)
            "energy_zap", "whoosh", "electronic_beep", "magic_shimmer", "teleport", "scanner_ping",
            // Structures/objects (15)
            "door", "bells", "chains", "glass_break", "creaking", "collapse", "coins", "page_turn",
            "fabric_rustle", "metal_clang", "writing", "lock", "gears", "wood_chop", "clatter",
            // Vehicles (8)
            "vehicle_engine", "vehicle_pass", "train", "sailing_ship", "cart", "rowboat", "airship",
            "steam_hiss",
            // Alarms (3)
            "alarm", "horn", "siren",
            // Mood beds (10)
            "dread", "tension", "eerie", "wonder", "serene", "melancholy", "triumphant", "romance",
            "mystery", "hope",
            // Body/intimacy (7)
            "heartbeat", "breathing", "clock_tick", "footsteps_run", "sigh", "panting", "snoring"
    ));

    /** Comma-separated join of {@link #KEYS}, computed once (used in LLM prompts). */
    public static final String KEYS_CSV = String.join(", ", KEYS);

    /**
     * Keys that can be the continuous ambience of a place: weather, water, landscape, room, crowd,
     * machinery (the lab's {@code PLACE_KEYS}).
     */
    public static final Set<String> PLACE_KEYS = keySet("airship", "arcane_hum", "battle_distant", "birdsong",
            "blizzard", "cave", "cicadas", "crowd_murmur", "desert", "dripping", "dungeon_cell", "encampment",
            "festive_crowd", "fire", "forest", "forge", "frogs", "garden", "hail", "harbor", "insects", "interior_room",
            "jungle", "library", "machine_hum", "market", "meadow", "mine", "mountain", "night_wildlife", "ocean", "plaza",
            "rain", "rain_on_window", "rapids", "river", "ruins", "sailing_ship", "sandstorm", "snowfall", "storm", "swamp",
            "temple", "throne_room", "train", "underwater", "volcano", "waterfall", "wildfire", "wind");

    /**
     * Event-type continuous sounds: their START is something the text narrates (weather breaks, a fire
     * catches, a crowd erupts, a vehicle sets off, machinery or bells start). A scene's LAYERED beds, the
     * only beds that may start or stop inside a scene (the lab's {@code LAYER_KEYS}).
     */
    public static final Set<String> LAYER_KEYS = keySet("airship", "alarm", "arcane_hum", "battle_distant", "bells",
            "blizzard", "bubbling", "cart", "commotion", "crowd_murmur", "festive_crowd", "fire", "gears", "hail",
            "machine_hum", "portal", "pouring", "rain", "reactor", "rowboat", "sailing_ship", "sandstorm", "siege",
            "siren", "snowfall", "storm", "swarm", "train", "vehicle_engine", "wildfire", "wind");

    /**
     * A character's own body or voice sound. Never a soundscape effect (owner decision 2026-12-02): the
     * voice engines perform these from the delivery pass's tags.
     */
    public static final Set<String> BODY_KEYS = keySet("breathing", "gasp", "laughter", "panting", "scream", "sigh",
            "snoring", "sobbing", "whispers");

    private static Set<String> keySet(String... keys) {
        return Collections.unmodifiableSet(new TreeSet<>(Arrays.asList(keys)));
    }

    /**
     * A SETTING key: the place itself (a room, a landscape, water, wildlife, a hall), which plays through
     * the whole scene: a place key that is not an event-type one.
     */
    public static boolean isSettingKey(String key) {
        return PLACE_KEYS.contains(key) && !LAYER_KEYS.contains(key);
    }

    /**
     * @return {@code true} if {@code key} is one of the controlled vocabulary keys.
     */
    public static boolean contains(String key) {
        return KEYS.contains(key);
    }
}
