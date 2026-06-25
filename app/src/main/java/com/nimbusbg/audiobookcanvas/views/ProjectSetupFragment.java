package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.databinding.ProjectSetupFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodels.ProjectWithMetadataViewModel;

import java.text.DateFormat;
import java.util.Date;
import java.util.Objects;

public class ProjectSetupFragment extends Fragment
{
    private ProjectSetupFragmentBinding binding;
    Context appActivityContext;
    
    String lastProjName;
    String lastBookName;
    String lastAuthorName;
    String lastDescriptionText;
    // True once the Room load has populated the fields and baselines. Guards the
    // auto-save in onPause() from firing before the project data has arrived, which
    // would otherwise compare empty EditTexts against null baselines and wipe the
    // project with blank values.
    private boolean isProjectLoaded;
    
    private ProjectWithMetadataViewModel projectWithMetadataViewModel;

    private static final String DELETE_PROJECT_REQUEST_KEY = "delete_project_request";
    
    /*
        private ArrayList<String> contentChunks;
        private int maxChunkSize = 1400;
        String openai_completions_endpoint = "https://api.openai.com/v1/completions";
        public static final String requestTag = "NamedEntityRecognitionRequest";
     */
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = ProjectSetupFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }
    
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        setHasOptionsMenu(true);
        super.onCreate(savedInstanceState);
    
        requireActivity().getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true /* enabled by default */) {
            @Override
            public void handleOnBackPressed() {
                Navigation.findNavController(getView()).navigate(R.id.actionBackToProjectList);
            }
        });
    }
    
    @Override
    public void onCreateOptionsMenu(Menu menu, MenuInflater inflater)
    {
        // Inflate the menu; this adds items to the action bar if it is present.
        inflater.inflate(R.menu.save_project_menu, menu);
        super.onCreateOptionsMenu(menu, inflater);
        
    }
    
    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item)
    {
        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        int optionItemID = item.getItemId();
        if (optionItemID == R.id.action_save_project)
        {
            updateCurrentProject();
            return true;
        }
        else if (optionItemID == R.id.action_delete_project)
        {
            confirmDeleteProject();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
    
    private void confirmDeleteProject()
    {
        ConfirmationDialogFragment.newInstance(
                DELETE_PROJECT_REQUEST_KEY,
                R.string.delete_project_dialog_title,
                R.string.delete_project_dialog_message,
                R.string.action_delete,
                R.string.action_cancel
        ).show(getChildFragmentManager(), "confirm_delete_project");
    }

    private void deleteProject()
    {
        if (getArguments() == null)
        {
            return;
        }
        int projectID = getArguments().getInt("projectID");
        // Capture the NavController while the view is attached; the delete completes
        // on a background executor and the view may be gone (e.g. rotation) by then.
        final NavController navController = NavHostFragment.findNavController(this);
        projectWithMetadataViewModel.deleteProjectWithMetadataById(projectID, () -> {
            if (!isAdded())
            {
                return;
            }
            requireActivity().runOnUiThread(() -> {
                if (isAdded() && getView() != null)
                {
                    navController.navigate(R.id.actionBackToProjectList);
                }
            });
        });
    }
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
        
        appActivityContext = this.getActivity();
        
        projectWithMetadataViewModel = new ViewModelProvider(NavHostFragment.findNavController(this).getViewModelStoreOwner(R.id.nav_graph)).get(ProjectWithMetadataViewModel.class);
        
        binding.changeVoicesBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                onChangeVoicesClicked(view);
            }
        });

        binding.charactersBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                onCharactersClicked(view);
            }
        });

        binding.processTxtBlockBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                onProcessChunkClicked(view);
            }
        });
    
        binding.openAudiobookBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                onOpenAudiobookClicked(view);
            }
        });

        binding.deleteProjectBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                confirmDeleteProject();
            }
        });

        // Re-registered on every view (re)creation so the confirmation dialog can deliver
        // its result back even after the screen was rotated while it was showing.
        getChildFragmentManager().setFragmentResultListener(DELETE_PROJECT_REQUEST_KEY,
                getViewLifecycleOwner(), (requestKey, result) -> {
                    if (result.getBoolean(ConfirmationDialogFragment.RESULT_CONFIRMED, false))
                    {
                        deleteProject();
                    }
                });
        
        // After a configuration change (e.g. rotation) Android automatically
        // restores the user's in-progress edits in the EditTexts. The Room LiveData
        // below delivers asynchronously (after view-state restoration), so if we let
        // it repopulate the editable fields it would clobber those unsaved edits with
        // the older persisted values. Only seed the editable fields from the DB on a
        // fresh load.
        boolean isViewStateRestored = savedInstanceState != null;

        // Note: the change-detection baselines (last*) are captured inside
        // loadSelectedProject()'s observer once the project data has actually been
        // loaded. Capturing them here would read the still-empty EditTexts, because
        // the Room LiveData delivers asynchronously after this method returns.
        loadSelectedProject(isViewStateRestored);
    }
    
    private void updateCurrentProject()
    {
        if (!isProjectLoaded || binding == null)
        {
            return;
        }
        if(!Objects.equals(lastProjName, binding.projName.getText().toString()) ||
        !Objects.equals(lastAuthorName, binding.authorName.getText().toString()) ||
        !Objects.equals(lastBookName, binding.bookName.getText().toString()) ||
        !Objects.equals(lastDescriptionText, binding.descriptionText.getText().toString()))
        {
            int projectID = getArguments().getInt("projectID");
            projectWithMetadataViewModel.updateProjectWithMetadata(projectID,
                    binding.projName.getText().toString(),
                    binding.bookName.getText().toString(),
                    binding.authorName.getText().toString(),
                    binding.descriptionText.getText().toString());
        }
    }
    
    private void loadSelectedProject(final boolean preserveUserEdits)
    {
        int projectID = getArguments().getInt("projectID");
        projectWithMetadataViewModel.getProjectWithMetadataById(projectID).observe(getViewLifecycleOwner(), new Observer<ProjectWithMetadata>()
        {
            @Override
            public void onChanged(@Nullable ProjectWithMetadata projectData)
            {
                if(projectData != null)
                {
                    // Update your UI here. Skip the user-editable fields when the view
                    // was restored after a config change — Android has already restored
                    // any unsaved edits there and we must not overwrite them.
                    if (!preserveUserEdits)
                    {
                        binding.projName.setText(projectData.project.getProjectName());
                        binding.bookName.setText(projectData.audiobookData.getBookTitle());
                        binding.authorName.setText(projectData.audiobookData.getAuthor());
                        binding.descriptionText.setText(projectData.audiobookData.getDescription());
                    }
                    binding.projFileVersion.setText(projectData.project.getProjectVersion());
                    binding.textFilePath.setText(projectData.project.getInputFilePath());

                    // Capture the change-detection baseline from the persisted values
                    // (now that the fields are populated). The Save action compares the
                    // current EditText contents against these with Objects.equals.
                    lastProjName = projectData.project.getProjectName();
                    lastBookName = projectData.audiobookData.getBookTitle();
                    lastAuthorName = projectData.audiobookData.getAuthor();
                    lastDescriptionText = projectData.audiobookData.getDescription();
                    isProjectLoaded = true;
    
                    int lastBlockID = projectData.project.getLastProcessedBlockId();
                    binding.lastProcessedBlock.setText(String.valueOf(lastBlockID));
    
                    if (projectData.project.getCompleted() || (lastBlockID == 0))
                    {
                        binding.percentCompletedLabel.setVisibility(View.VISIBLE);
                        binding.percentCompleted.setVisibility(View.VISIBLE);
                    } else
                    {
                        binding.percentCompletedLabel.setVisibility(View.GONE);
                        binding.percentCompleted.setVisibility(View.GONE);
                    }
    
                    if (lastBlockID == 0)
                    {
                        binding.percentCompleted.setText("0%");
                        binding.processTxtBlockBtn.setVisibility(View.VISIBLE);
                        binding.processTxtBlockBtn.setText(R.string.start_processing_btn_label);
                        binding.openAudiobookBtn.setVisibility(View.GONE);
                    } else if (projectData.project.getCompleted())
                    {
                        binding.percentCompleted.setText("100%");
                        binding.processTxtBlockBtn.setVisibility(View.GONE);
                        binding.openAudiobookBtn.setVisibility(View.VISIBLE);
                    } else
                    {
                        binding.processTxtBlockBtn.setVisibility(View.VISIBLE);
                        binding.processTxtBlockBtn.setText(R.string.continue_processing_btn_label);
                        binding.openAudiobookBtn.setVisibility(View.GONE);
                    }
    
                    Date lastModifiedDate = projectData.project.getLastModified();
                    binding.lastEditedOn.setText(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(lastModifiedDate));
    
                    Date createdOnDate = projectData.project.getCreatedOn();
                    binding.createdOn.setText(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(createdOnDate));
    
                    binding.appVersion.setText(projectData.appInfo.getAppVersion());
                    binding.osVersion.setText(projectData.appInfo.getOsVersion());
                    binding.deviceName.setText(projectData.appInfo.getDeviceType());
                }
            }
        });
    }
    
    public void onChangeVoicesClicked(View view)
    {
        Bundle bundle = new Bundle();
        bundle.putInt("projectID", getArguments().getInt("projectID"));
        Navigation.findNavController(getView()).navigate(R.id.actionChangeCharacterVoices, bundle);
    }

    public void onCharactersClicked(View view)
    {
        Bundle bundle = new Bundle();
        bundle.putInt("projectID", getArguments().getInt("projectID"));
        Navigation.findNavController(getView()).navigate(R.id.actionOpenCharacters, bundle);
    }

    private Bundle MakeBundleForTextProcessing()
    {
        Bundle bundle = new Bundle();
        bundle.putInt("projectID", getArguments().getInt("projectID"));
        bundle.putBoolean("isNewProject", false);
        bundle.putString("txtFileUri", binding.textFilePath.getText().toString());
        return bundle;
    }
    
    public void onProcessChunkClicked(View view)
    {
        Navigation.findNavController(getView()).navigate(R.id.actionContinueProcessing, MakeBundleForTextProcessing());
    }
    
    public void onOpenAudiobookClicked(View view)
    {
        Toast.makeText(this.getActivity(), "Open Audiobook", Toast.LENGTH_LONG).show();
    }
    
    @Override
    public void onPause()
    {
        super.onPause();
        // Persist any in-progress edits when leaving the screen. Saving only happens
        // explicitly via the Save menu action, but the user also expects edits to
        // survive when they navigate away (back button, Process / Change Voices, or
        // backgrounding the app). updateCurrentProject() is a no-op unless a field
        // actually changed, so this is cheap and safe to call here.
        updateCurrentProject();
    }

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        binding = null;
    }
}