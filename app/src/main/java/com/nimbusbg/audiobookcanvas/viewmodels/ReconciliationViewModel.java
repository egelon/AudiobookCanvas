package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.listeners.ReconciliationProposalListener;
import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import com.nimbusbg.audiobookcanvas.data.model.ProposedMerge;
import com.nimbusbg.audiobookcanvas.data.repository.AudiobookRepository;

import java.util.List;

public class ReconciliationViewModel extends AndroidViewModel
{
    private final AudiobookRepository databaseRepository;
    private final int projectId;
    private final int textblockId;

    private final MutableLiveData<List<ProposedMerge>> proposals = new MutableLiveData<>();
    private final MutableLiveData<Boolean> loading = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> applied = new MutableLiveData<>(false);
    private final MutableLiveData<String> error = new MutableLiveData<>();

    private List<MergeUndoRecord> lastUndoRecords;

    public ReconciliationViewModel(@NonNull Application application, int projectId, int textblockId)
    {
        super(application);
        this.databaseRepository = new AudiobookRepository(application);
        this.projectId = projectId;
        this.textblockId = textblockId;
    }

    public int getProjectId() { return projectId; }
    public int getTextblockId() { return textblockId; }

    public LiveData<List<ProposedMerge>> getProposals() { return proposals; }
    public LiveData<Boolean> getLoading() { return loading; }
    public LiveData<Boolean> getApplied() { return applied; }
    public LiveData<String> getError() { return error; }

    /** Call once on screen load. */
    public void loadProposals()
    {
        if (Boolean.TRUE.equals(loading.getValue())) { return; }
        loading.postValue(true);
        databaseRepository.proposeReconciliation(projectId, new ReconciliationProposalListener()
        {
            @Override
            public void onProposals(List<ProposedMerge> result)
            {
                loading.postValue(false);
                proposals.postValue(result);
            }

            @Override
            public void onError(String message)
            {
                loading.postValue(false);
                error.postValue(message);
            }
        });
    }

    public void applyApprovedMerges(List<ProposedMerge> approved)
    {
        loading.postValue(true);
        databaseRepository.applyMerges(approved, new MergeAppliedListener()
        {
            @Override
            public void onMergesApplied(List<MergeUndoRecord> undoRecords)
            {
                lastUndoRecords = undoRecords;
                loading.postValue(false);
                applied.postValue(true);
            }

            @Override
            public void onError(String message)
            {
                loading.postValue(false);
                error.postValue(message);
            }
        });
    }

    /** Optional in-screen undo of the last apply. */
    public void undoLastApply()
    {
        if (lastUndoRecords == null || lastUndoRecords.isEmpty()) { return; }
        databaseRepository.undoMerges(lastUndoRecords, new MergeAppliedListener()
        {
            @Override public void onMergesApplied(List<MergeUndoRecord> undoRecords) { lastUndoRecords = null; }
            @Override public void onError(String message) { error.postValue(message); }
        });
    }
}
