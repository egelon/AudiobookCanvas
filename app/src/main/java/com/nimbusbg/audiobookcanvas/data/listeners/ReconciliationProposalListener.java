package com.nimbusbg.audiobookcanvas.data.listeners;

import com.nimbusbg.audiobookcanvas.data.model.ProposedMerge;
import java.util.List;

public interface ReconciliationProposalListener
{
    void onProposals(List<ProposedMerge> proposals);
    void onError(String message);
}
