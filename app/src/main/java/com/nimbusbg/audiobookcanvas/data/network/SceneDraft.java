package com.nimbusbg.audiobookcanvas.data.network;

import java.io.Serializable;
import java.util.List;

/**
 * A plain, dependency-free holder produced by the scene analyzers (tasks 09/10)
 * and consumed by {@code SceneRepository.persistScenes}.
 *
 * <p>Analyzers only emit the <b>raw mood signal</b> — valence/arousal (V-A) — plus
 * the byte-offset span and (optionally) a short description and the participants.
 * The {@code primary}/{@code secondary} atmosphere families and the discrete
 * {@code intensity_level} are DERIVED at persist time from V-A via
 * {@code MoodVocabulary} (see {@code SceneRepository}), so both the free on-device
 * analyzer and the LLM analyzer stay consistent and never need to agree on the
 * family vocabulary themselves.
 *
 * <p>Offsets are UTF-8 BYTE offsets into the immutable per-project source file
 * ({@code [startOffset, endOffset)}, end exclusive), consistent with
 * {@code TextBlock}/{@code Scene} offsets and {@code BookSourceRepository.readSpan}.
 */
public class SceneDraft implements Serializable {

    private final long startOffset;
    private final long endOffset;
    private final double valence;
    private final double arousal;
    private final String description;          // optional, may be null
    private final List<String> participantNames; // optional, may be null
    private final List<Integer> participantIds;  // optional, may be null

    /**
     * Raw genre-neutral semantic {@code sound_cues} JSON emitted by the LLM analyzer
     * for this scene, captured verbatim to be resolved to concrete assets in a later
     * phase. Optional; may be null (e.g. on-device analyzer emits none). Set via
     * {@link #setSoundCuesJson(String)} so existing constructors stay unchanged.
     */
    private String soundCuesJson;             // optional, may be null

    /**
     * For a scene that CONTINUES one open at the chunk start: the byte where this chunk's part of it
     * begins, so the stored earlier part's timed sound cues are merged in on persist
     * ({@code ContinuedSceneCues}); -1 for every other scene.
     */
    private long continuationFrom = -1;

    /**
     * Canonical cast name of the character whose FIRST-PERSON perspective narrates
     * this scene, or null when the scene is narrated in third person. The parser
     * normalizes the wire format's empty-string convention to null, so downstream
     * only ever sees null-or-name. Optional; set via {@link #setPovCharacter(String)}
     * so existing constructors stay unchanged.
     */
    private String povCharacter;              // optional, may be null

    public SceneDraft(long startOffset, long endOffset, double valence, double arousal) {
        this(startOffset, endOffset, valence, arousal, null, null, null);
    }

    public SceneDraft(long startOffset, long endOffset, double valence, double arousal,
                      String description) {
        this(startOffset, endOffset, valence, arousal, description, null, null);
    }

    public SceneDraft(long startOffset, long endOffset, double valence, double arousal,
                      String description, List<String> participantNames,
                      List<Integer> participantIds) {
        this.startOffset = startOffset;
        this.endOffset = endOffset;
        this.valence = valence;
        this.arousal = arousal;
        this.description = description;
        this.participantNames = participantNames;
        this.participantIds = participantIds;
    }

    public long getStartOffset() {
        return startOffset;
    }

    public long getEndOffset() {
        return endOffset;
    }

    public double getValence() {
        return valence;
    }

    public double getArousal() {
        return arousal;
    }

    public String getDescription() {
        return description;
    }

    public List<String> getParticipantNames() {
        return participantNames;
    }

    public List<Integer> getParticipantIds() {
        return participantIds;
    }

    public String getSoundCuesJson() {
        return soundCuesJson;
    }

    public void setSoundCuesJson(String soundCuesJson) {
        this.soundCuesJson = soundCuesJson;
    }

    public long getContinuationFrom() {
        return continuationFrom;
    }

    public void setContinuationFrom(long continuationFrom) {
        this.continuationFrom = continuationFrom;
    }

    public String getPovCharacter() {
        return povCharacter;
    }

    public void setPovCharacter(String povCharacter) {
        this.povCharacter = povCharacter;
    }
}
