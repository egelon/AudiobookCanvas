package com.nimbusbg.audiobookcanvas.viewmodelfactories;

import android.app.Application;

import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.nimbusbg.audiobookcanvas.viewmodels.ReconciliationViewModel;

public class ReconciliationViewModelFactory implements ViewModelProvider.Factory
{
    private Application mApplication;
    private int mProjectId;
    private int mTextblockId;

    public ReconciliationViewModelFactory(Application application, int projectId, int textblockId)
    {
        mApplication = application;
        mProjectId = projectId;
        mTextblockId = textblockId;
    }

    @Override
    public <T extends ViewModel> T create(Class<T> modelClass)
    {
        return (T) new ReconciliationViewModel(mApplication, mProjectId, mTextblockId);
    }
}
