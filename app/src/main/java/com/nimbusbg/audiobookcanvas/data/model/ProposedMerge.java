package com.nimbusbg.audiobookcanvas.data.model;

import java.util.List;

/** A merge the user is asked to confirm (Phase 2 U1). Built by the engine from an
 *  adjudicated group; the UI toggles {@link #approved}; applyMerges consumes the approved set. */
public class ProposedMerge
{
    public int projectId;
    public String survivorName;
    public List<String> loserNames;
    public double confidence;
    public List<String> displayMembers; // survivor + losers, for display
    public boolean approved = true;

    public int similarityPercent; // 0..100: weakest internal pairwise AliasMatcher.similarity * 100

    public int getSimilarityPercent() { return similarityPercent; }

    public ProposedMerge(int projectId, String survivorName, List<String> loserNames,
                         double confidence, List<String> displayMembers)
    {
        this.projectId = projectId;
        this.survivorName = survivorName;
        this.loserNames = loserNames;
        this.confidence = confidence;
        this.displayMembers = displayMembers;
    }
}
