package com.nimbusbg.audiobookcanvas.data.network;

import java.util.List;

/** Parsed adjudicator response: zero or more same-person groups. The model MAY split
 *  a candidate cluster into several groups, or return singleton groups (= decline merge). */
public class MergeAdjudicationResult
{
    private List<MergeGroup> groups;

    public List<MergeGroup> getGroups() { return groups; }
    public void setGroups(List<MergeGroup> groups) { this.groups = groups; }
}
