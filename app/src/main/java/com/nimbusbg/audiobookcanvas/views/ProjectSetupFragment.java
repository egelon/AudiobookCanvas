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
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.databinding.ProjectSetupFragmentBinding;
import com.nimbusbg.audiobookcanvas.util.BookCloth;
import com.nimbusbg.audiobookcanvas.util.DeleteConfirmation;
import com.nimbusbg.audiobookcanvas.util.DeleteDialogMessage;
import com.nimbusbg.audiobookcanvas.util.UriDisplayName;
import com.nimbusbg.audiobookcanvas.viewmodels.ProjectWithMetadataViewModel;

import java.text.DateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;

public class ProjectSetupFragment extends Fragment
{
    private ProjectSetupFragmentBinding binding;
    // The stored source URI; textFilePath only displays its resolved file name.
    private String inputFileUri = "";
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
    private RegenerateElevenLabsSection regenerateElevenLabs;

    private static final String DELETE_PROJECT_REQUEST_KEY = "delete_project_request";
    private static final String DELETE_PROJECT_DIALOG_TAG = "confirm_delete_project";
    private static final String CLEAR_AUDIO_CACHE_REQUEST_KEY = "clear_audio_cache_request";
    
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
    
    /**
     * The dialog names the project it deletes (name, book file, scene count), so it is asked
     * for here and opened by {@link #showDeleteProjectDialog} when those have been read.
     */
    private void confirmDeleteProject()
    {
        if (getArguments() == null)
        {
            return;
        }
        projectWithMetadataViewModel.requestProjectDeleteConfirmation(getArguments().getInt("projectID"));
    }

    private void showDeleteProjectDialog(@Nullable DeleteConfirmation confirmation)
    {
        if (confirmation == null)
        {
            return;
        }
        // One-shot: taken here, so a rotation does not reopen a dialog the user has closed.
        projectWithMetadataViewModel.consumeProjectDeleteConfirmation();
        // Delete removes THIS screen's project, so only a dialog that names it may open.
        if (getArguments() == null
                || !confirmation.names(Collections.singletonList(getArguments().getInt("projectID")))
                || getChildFragmentManager().findFragmentByTag(DELETE_PROJECT_DIALOG_TAG) != null)
        {
            return;
        }
        ConfirmationDialogFragment.newInstance(
                DELETE_PROJECT_REQUEST_KEY,
                R.string.delete_project_dialog_title,
                DeleteDialogMessage.build(getResources(), confirmation.summaries,
                        R.string.delete_project_dialog_message),
                R.string.action_delete,
                R.string.action_cancel
        ).show(getChildFragmentManager(), DELETE_PROJECT_DIALOG_TAG);
    }

    private void confirmClearAudioCache()
    {
        // The cache exists precisely to avoid re-paying for unchanged voice lines, so
        // clearing it must be a deliberate choice — the dialog spells out the cost.
        ConfirmationDialogFragment.newInstance(
                CLEAR_AUDIO_CACHE_REQUEST_KEY,
                R.string.clear_audio_cache_dialog_title,
                R.string.clear_audio_cache_dialog_message,
                R.string.action_clear_cache,
                R.string.action_cancel
        ).show(getChildFragmentManager(), "confirm_clear_audio_cache");
    }

    private void clearAudioCache()
    {
        if (getArguments() == null)
        {
            return;
        }
        int projectID = getArguments().getInt("projectID");
        projectWithMetadataViewModel.clearAudioCache(projectID, () -> {
            // Completes on the repository's background executor; the view may be gone.
            if (!isAdded())
            {
                return;
            }
            requireActivity().runOnUiThread(() -> {
                if (isAdded())
                {
                    Toast.makeText(requireContext(), R.string.audio_cache_cleared_toast, Toast.LENGTH_SHORT).show();
                }
            });
        });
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

        binding.clearAudioCacheBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                confirmClearAudioCache();
            }
        });

        // Next to "Clear audio cache": shown only while the book has stored ElevenLabs sounds.
        if (getArguments() != null)
        {
            regenerateElevenLabs = new RegenerateElevenLabsSection(this, binding.regenerateElevenLabsSoundsBtn,
                    getArguments().getInt("projectID"), RegenerateElevenLabsSection.of(requireContext()),
                    AudiobookProjectDatabase.databaseWriteExecutor);
        }

        // Re-registered on every view (re)creation so the confirmation dialogs can deliver
        // their result back even after the screen was rotated while one was showing.
        getChildFragmentManager().setFragmentResultListener(DELETE_PROJECT_REQUEST_KEY,
                getViewLifecycleOwner(), (requestKey, result) -> {
                    if (result.getBoolean(ConfirmationDialogFragment.RESULT_CONFIRMED, false))
                    {
                        deleteProject();
                    }
                });

        // A confirmation asked for on an earlier visit to this screen is not this visit's:
        // only a rebuilt view (rotation, fold) takes over one that is still on its way.
        if (savedInstanceState == null)
        {
            projectWithMetadataViewModel.consumeProjectDeleteConfirmation();
        }
        projectWithMetadataViewModel.getProjectDeleteConfirmation()
                .observe(getViewLifecycleOwner(), this::showDeleteProjectDialog);

        getChildFragmentManager().setFragmentResultListener(CLEAR_AUDIO_CACHE_REQUEST_KEY,
                getViewLifecycleOwner(), (requestKey, result) -> {
                    if (result.getBoolean(ConfirmationDialogFragment.RESULT_CONFIRMED, false))
                    {
                        clearAudioCache();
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
        observeProjectStats();
    }

    /**
     * The live whole-audiobook progress card + the process button's label: "Start
     * Processing" until the FIRST scene lands (i.e. no LLM pass has produced anything
     * yet), then "Continue Processing". Per-language audio rows appear only once that
     * language has at least one baked page.
     */
    private void observeProjectStats()
    {
        int projectID = getArguments().getInt("projectID");
        projectWithMetadataViewModel.getProjectStats(projectID).observe(getViewLifecycleOwner(), stats -> {
            if (binding == null || stats == null)
            {
                return;
            }
            binding.processTxtBlockBtn.setText(stats.scenesTotal > 0
                    ? R.string.continue_processing_btn_label
                    : R.string.start_processing_btn_label);

            binding.statsChunks.setText(getString(R.string.stats_ratio,
                    stats.blocksProcessed, stats.blocksTotal));
            binding.statsScenes.setText(getString(R.string.stats_scenes_value,
                    stats.scenesTotal, stats.scenesReviewed));
            binding.statsCharacters.setText(String.valueOf(stats.charactersTotal));
            binding.statsAudio.setText(getString(R.string.stats_ratio,
                    stats.scenesWithOriginalAudio, stats.scenesTotal));

            bindLangRow(binding.statsAudioBgRow, binding.statsAudioBg, stats, "bg_BG");
            bindLangRow(binding.statsAudioFrRow, binding.statsAudioFr, stats, "fr_FR");
        });
    }

    private void bindLangRow(View row, android.widget.TextView value,
                             com.nimbusbg.audiobookcanvas.util.ProjectStats stats, String lang)
    {
        Integer count = stats.scenesWithAudioByLang.get(lang);
        boolean show = count != null && count > 0;
        row.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show)
        {
            value.setText(getString(R.string.stats_ratio, count, stats.scenesTotal));
        }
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
                    bindClothHeader(projectData);
                    binding.projFileVersion.setText(projectData.project.getProjectVersion());
                    inputFileUri = projectData.project.getInputFilePath();
                    binding.textFilePath.setText(UriDisplayName.forDisplay(requireContext().getContentResolver(), inputFileUri));

                    // Capture the change-detection baseline from the persisted values
                    // (now that the fields are populated). The Save action compares the
                    // current EditText contents against these with Objects.equals.
                    lastProjName = projectData.project.getProjectName();
                    lastBookName = projectData.audiobookData.getBookTitle();
                    lastAuthorName = projectData.audiobookData.getAuthor();
                    lastDescriptionText = projectData.audiobookData.getDescription();
                    isProjectLoaded = true;

                    // The player is always reachable; it shows its own empty state until
                    // a scene page has been baked. The process button and the progress
                    // card are driven by the LIVE stats observer (see onViewCreated) —
                    // the legacy lastProcessedBlockId/isCompleted fields are never
                    // written by the current pipeline.
                    binding.openAudiobookBtn.setVisibility(View.VISIBLE);
                    binding.processTxtBlockBtn.setVisibility(View.VISIBLE);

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
    
    /** The cloth header: the book in its own cloth colour, gilt monogram + title. */
    private void bindClothHeader(ProjectWithMetadata projectData)
    {
        String title = projectData.audiobookData != null ? projectData.audiobookData.getBookTitle() : null;
        if (title == null || title.trim().isEmpty())
        {
            title = projectData.project.getProjectName();
        }
        binding.setupClothHeader.setCardBackgroundColor(
                BookCloth.forProject(requireContext(), projectData.project.getId()));
        binding.setupMonogram.setText(BookCloth.monogram(title));
        binding.setupHeaderTitle.setText(title);

        StringBuilder meta = new StringBuilder();
        if (projectData.audiobookData != null)
        {
            String author = projectData.audiobookData.getAuthor();
            if (author != null && !author.trim().isEmpty())
            {
                meta.append(author.trim());
            }
            String language = projectData.audiobookData.getLanguage();
            if (language != null && !language.trim().isEmpty())
            {
                String display = Locale.forLanguageTag(language.trim().replace('_', '-')).getDisplayLanguage();
                if (meta.length() > 0)
                {
                    meta.append(" · ");
                }
                meta.append(display.isEmpty() ? language.trim() : display);
            }
        }
        binding.setupHeaderMeta.setText(meta);
        binding.setupHeaderMeta.setVisibility(meta.length() == 0 ? View.GONE : View.VISIBLE);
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
        bundle.putString("txtFileUri", inputFileUri);
        return bundle;
    }
    
    public void onProcessChunkClicked(View view)
    {
        Navigation.findNavController(getView()).navigate(R.id.actionContinueProcessing, MakeBundleForTextProcessing());
    }
    
    public void onOpenAudiobookClicked(View view)
    {
        Bundle bundle = new Bundle();
        bundle.putInt("projectID", getArguments().getInt("projectID"));
        Navigation.findNavController(getView()).navigate(R.id.actionOpenPlayer, bundle);
    }
    
    @Override
    public void onResume()
    {
        super.onResume();
        // Scene jobs may have bought (or the user deleted) sounds since the screen was last shown.
        if (regenerateElevenLabs != null)
        {
            regenerateElevenLabs.refresh();
        }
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
        regenerateElevenLabs = null;
        binding = null;
    }
}