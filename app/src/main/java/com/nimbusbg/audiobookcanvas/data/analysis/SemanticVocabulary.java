package com.nimbusbg.audiobookcanvas.data.analysis;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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
     * @return {@code true} if {@code key} is one of the controlled vocabulary keys.
     */
    public static boolean contains(String key) {
        return KEYS.contains(key);
    }
}
