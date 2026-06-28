package com.nimbusbg.audiobookcanvas.data.network;

import java.util.List;

/** One adjudicated same-person group returned by the merge adjudicator (Phase 2 U1). */
public class MergeGroup
{
    private String canonical_name;
    private List<String> members;
    private double confidence;

    public String getCanonical_name() { return canonical_name; }
    public void setCanonical_name(String canonical_name) { this.canonical_name = canonical_name; }
    public List<String> getMembers() { return members; }
    public void setMembers(List<String> members) { this.members = members; }
    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }
}
