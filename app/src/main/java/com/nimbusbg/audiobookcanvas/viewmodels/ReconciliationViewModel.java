package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.DeletedItemListener;
import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.listeners.ReconciliationProposalListener;
import com.nimbusbg.audiobookcanvas.data.listeners.RosterFrozenListener;
import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import com.nimbusbg.audiobookcanvas.data.model.ProposedMerge;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;
import com.nimbusbg.audiobookcanvas.util.MergePreferences;

import java.util.ArrayList;
import java.util.List;

public class ReconciliationViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final int projectId;
    private final int textblockId; // retained for factory compatibility; unused in the new flow

    // Proposals the USER must review on-screen (the < threshold set, or all when auto-merge is off).
    private final MutableLiveData<List<ProposedMerge>> proposalsToReview = new MutableLiveData<>();
    private final MutableLiveData<Boolean> loading = new MutableLiveData<>(false);
    // One-shot terminal signal: the Fragment popBackStack()s when this turns true.
    private final MutableLiveData<Boolean> finished = new MutableLiveData<>(false);
    private final MutableLiveData<String> error = new MutableLiveData<>();

    private boolean started = false;   // guard loadProposals against re-entry
    private boolean decided = false;   // guard the terminal action (freeze OR discard) to once

    public ReconciliationViewModel(@NonNull Application application, int projectId, int textblockId)
    {
        super(application);
        this.databaseRepository = new AudiobookRepository(application);
        this.projectId = projectId;
        this.textblockId = textblockId;
    }

    public int getProjectId() { return projectId; }
    public int getTextblockId() { return textblockId; }
    public LiveData<List<ProposedMerge>> getProposalsToReview() { return proposalsToReview; }
    public LiveData<Boolean> getLoading() { return loading; }
    public LiveData<Boolean> getFinished() { return finished; }
    public LiveData<String> getError() { return error; }
    public boolean isDecided() { return decided; }

    public void loadProposals()
    {
        if (started) { return; }
        started = true;
        loading.postValue(true);
        databaseRepository.proposeReconciliation(projectId, new ReconciliationProposalListener()
        {
            @Override
            public void onProposals(List<ProposedMerge> result) { onProposalsReady(result); }

            @Override
            public void onError(String message)
            {
                loading.postValue(false);
                error.postValue(message);
                // Don't strand the user: nothing reconciled -> freeze so Pass 2 can proceed.
                finishWithFreeze();
            }
        });
    }

    private void onProposalsReady(List<ProposedMerge> result)
    {
        loading.postValue(false);
        final List<ProposedMerge> all = (result == null) ? new ArrayList<>() : result;
        final Context ctx = getApplication();
        final boolean autoEnabled = MergePreferences.isAutoMergeEnabled(ctx);
        final int threshold = MergePreferences.getAutoMergeThresholdPercent(ctx);

        if (!autoEnabled)
        {
            if (all.isEmpty()) { finishWithFreeze(); return; }   // nothing to reconcile -> freeze + return
            proposalsToReview.postValue(all);                    // auto OFF -> show ALL proposals
            return;
        }

        // Auto-merge ON: split by similarity threshold.
        final List<ProposedMerge> auto = new ArrayList<>();
        final List<ProposedMerge> manual = new ArrayList<>();
        for (ProposedMerge pm : all)
        {
            if (pm == null) { continue; }
            if (pm.similarityPercent >= threshold) { pm.approved = true; auto.add(pm); }
            else { manual.add(pm); }
        }

        if (auto.isEmpty())
        {
            if (manual.isEmpty()) { finishWithFreeze(); return; }  // no proposals -> freeze + return
            proposalsToReview.postValue(manual);                    // show the < threshold set
            return;
        }

        // Apply the >= threshold set first, THEN decide whether a review screen is still needed.
        loading.postValue(true);
        databaseRepository.applyMerges(auto, new MergeAppliedListener()
        {
            @Override
            public void onMergesApplied(List<MergeUndoRecord> undoRecords)
            {
                loading.postValue(false);
                if (manual.isEmpty()) { finishWithFreeze(); }       // all >= threshold -> nothing to review
                else { proposalsToReview.postValue(manual); }       // remainder shown for manual review
            }

            @Override
            public void onError(String message)
            {
                loading.postValue(false);
                error.postValue(message);
                finishWithFreeze();
            }
        });
    }

    /** User tapped Apply on the manually-reviewed set. */
    public void applyAndFreeze(List<ProposedMerge> approved)
    {
        if (decided) { return; }
        loading.postValue(true);
        databaseRepository.applyMerges(approved, new MergeAppliedListener()
        {
            @Override
            public void onMergesApplied(List<MergeUndoRecord> undoRecords)
            {
                loading.postValue(false);
                finishWithFreeze();
            }

            @Override
            public void onError(String message)
            {
                loading.postValue(false);
                error.postValue(message);
            }
        });
    }

    /** Reject path (Skip button / system Back / navigating away): wipe cast, leave roster unfrozen. */
    public void reject()
    {
        if (decided) { return; }
        decided = true;
        databaseRepository.discardCast(projectId, new DeletedItemListener()
        {
            @Override public void onDelete() { finished.postValue(true); }
        });
    }

    private void finishWithFreeze()
    {
        if (decided) { return; }
        decided = true;
        databaseRepository.freezeRoster(projectId, new RosterFrozenListener()
        {
            @Override public void onRosterFrozen(boolean frozen) { finished.postValue(true); }
        });
    }
}
