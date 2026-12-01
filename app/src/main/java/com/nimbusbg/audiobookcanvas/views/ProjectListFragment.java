package com.nimbusbg.audiobookcanvas.views;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.view.ActionMode;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.relations.BlockStateSummary;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.databinding.ProjectListFragmentBinding;
import com.nimbusbg.audiobookcanvas.util.DeleteConfirmation;
import com.nimbusbg.audiobookcanvas.util.DeleteDialogMessage;
import com.nimbusbg.audiobookcanvas.util.ShelfStatus;
import com.nimbusbg.audiobookcanvas.viewmodels.ProjectWithMetadataViewModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ProjectListFragment extends Fragment
{

    private ProjectListFragmentBinding binding;
    private ProjectWithMetadataViewModel projectWithMetadataViewModel;
    private ProjectAdapter projectAdapter;
    // Latest emissions of the two shelf streams; the summary line needs both.
    private List<ProjectWithMetadata> latestProjects = new ArrayList<>();
    private List<BlockStateSummary> latestSummaries = new ArrayList<>();
    private ActionMode selectionActionMode;
    private static final String KEY_SELECTED_PROJECT_IDS = "selected_project_ids";
    private static final String DELETE_PROJECTS_REQUEST_KEY = "delete_projects_request";
    private static final String DELETE_PROJECTS_DIALOG_TAG = "confirm_delete_projects";
    
    
    @Override
    public View onCreateView(
            LayoutInflater inflater, ViewGroup container,
            Bundle savedInstanceState
    )
    {
        binding = ProjectListFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }
    
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        setHasOptionsMenu(true);
        super.onCreate(savedInstanceState);
    }
    
    @Override
    public void onCreateOptionsMenu(Menu menu, MenuInflater inflater)
    {
        // Inflate the menu; this adds items to the action bar if it is present.
        inflater.inflate(R.menu.settings_menu, menu);
        super.onCreateOptionsMenu(menu, inflater);
    }
    
    
    //TODO: Can't I use Fragment.findNavController() here?
    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item)
    {
        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        int optionItemID = item.getItemId();
        switch (optionItemID)
        {
            case R.id.action_settings:
                //Navigation.findNavController(this.getView()).navigate(R.id.SettingsFragment);
                NavHostFragment.findNavController(this).navigate(R.id.SettingsFragment);
                //((MainActivity)this.getActivity()).getNavController().navigate(R.id.SettingsFragment);
                return true;
            case R.id.action_about:
                NavHostFragment.findNavController(this).navigate(R.id.AboutFragment);
                //((MainActivity)this.getActivity()).getNavController().navigate(R.id.AboutFragment);
                return true;
            case R.id.action_sound_packs:
                NavHostFragment.findNavController(this).navigate(R.id.SoundBundlesFragment);
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }
    
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
        
        String bundleKey_projID = "projectID";
        String bundleKey_isNewProj = "isNewProject";
        
        //TODO: TEST IF THIS WORKS
        //NavController navController = Fragment.findNavController(this);
        //NavController navController = NavHostFragment.findNavController(this);
        //NavBackStackEntry backStackEntry = navController.getBackStackEntry(R.id.nav_graph);
        
        //TODO: TRY THE FOLLOWING:

        //projectWithMetadataViewModel = new ViewModelProvider(requireActivity()).get(ProjectWithMetadataViewModel.class);
        
        // The ViewModel is scoped to the `nav_graph` Navigation graph
        projectWithMetadataViewModel = new ViewModelProvider(NavHostFragment.findNavController(this).getViewModelStoreOwner(R.id.nav_graph)).get(ProjectWithMetadataViewModel.class);
    
        // Project creation (and the project list) unlocks only once the key has passed the
        // Settings "Validate API key" check — a merely non-empty key is not enough.
        if(!projectWithMetadataViewModel.hasValidatedApiKey())
        {
            binding.addApiKeyText.setText(projectWithMetadataViewModel.usesCloudModel()
                    ? R.string.setup_analysis_text
                    : projectWithMetadataViewModel.hasApiKey()
                    ? R.string.validate_api_key_text
                    : R.string.add_api_key_text);
            binding.apiKeyCard.setVisibility(View.VISIBLE);
            binding.tutorialArrow.setVisibility(View.VISIBLE);
            binding.emptyState.setVisibility(View.GONE);
            binding.fabAddProject.setVisibility(View.GONE);
            binding.projectsRecyclerView.setVisibility(View.GONE);
        }
        else
        {
            binding.apiKeyCard.setVisibility(View.GONE);
            binding.tutorialArrow.setVisibility(View.GONE);
            binding.fabAddProject.setVisibility(View.VISIBLE);
            binding.projectsRecyclerView.setVisibility(View.VISIBLE);
    
            RecyclerView projectRecyclerView = binding.projectsRecyclerView;
            // One column on phones, a card grid on unfolded foldables / tablets (res/values-w*/integers.xml)
            projectRecyclerView.setLayoutManager(new GridLayoutManager(getActivity(), getResources().getInteger(R.integer.list_columns)));
            projectRecyclerView.setHasFixedSize(true);
    
            projectAdapter = new ProjectAdapter();
            projectRecyclerView.setAdapter(projectAdapter);


            projectAdapter.setOnProjectClickListener(new ProjectAdapter.OnProjectClickListener()
            {
                @Override
                public void onProjectClicked(ProjectWithMetadata project)
                {
                    Bundle bundle = new Bundle();
                    bundle.putInt(bundleKey_projID, project.project.getId());
                    bundle.putBoolean(bundleKey_isNewProj, false);

                    Navigation.findNavController(getView()).navigate(R.id.actionProjectSelected, bundle);
                }
            });

            projectAdapter.setSelectionListener(new ProjectAdapter.SelectionListener()
            {
                @Override
                public void onSelectionStarted()
                {
                    if (selectionActionMode == null)
                    {
                        selectionActionMode = ((AppCompatActivity) requireActivity())
                                .startSupportActionMode(selectionActionModeCallback);
                    }
                }

                @Override
                public void onSelectionChanged(int selectedCount)
                {
                    if (selectedCount == 0)
                    {
                        // Nothing selected anymore — leave selection mode.
                        if (selectionActionMode != null)
                        {
                            selectionActionMode.finish();
                        }
                    }
                    else if (selectionActionMode != null)
                    {
                        selectionActionMode.setTitle(getString(R.string.projects_selected_count, selectedCount));
                    }
                }
            });
    
            //load all projects into the recycler view
            projectWithMetadataViewModel.getAllProjectsWithMetadata().observe(getViewLifecycleOwner(),
                    new Observer<List<ProjectWithMetadata>>()
                    {
                        @Override
                        public void onChanged(@Nullable List<ProjectWithMetadata> projects)
                        {
                            //update our recycler view
                            projectAdapter.setProjects(projects);

                            //show the empty state when there are no projects yet
                            boolean isEmpty = (projects == null || projects.isEmpty());
                            binding.emptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
                            latestProjects = isEmpty ? new ArrayList<>() : projects;
                            renderShelfSummary();
                            binding.projectsRecyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
                        }
                    });
    
            // Pills, strips and the summary line follow the chunks' live states.
            projectWithMetadataViewModel.getBlockStateSummaries().observe(getViewLifecycleOwner(),
                    summaries -> {
                        latestSummaries = summaries != null ? summaries : new ArrayList<>();
                        projectAdapter.setBlockSummaries(latestSummaries);
                        renderShelfSummary();
                    });

            binding.fabAddProject.setOnClickListener(new View.OnClickListener()
            {
                @Override
                public void onClick(View view)
                {
                    Navigation.findNavController(getView()).navigate(R.id.actionProjectAdded);
                }
            });

            // Re-registered on every view (re)creation so the delete-confirmation dialog
            // can deliver its result even after the screen was rotated while it was open.
            getChildFragmentManager().setFragmentResultListener(DELETE_PROJECTS_REQUEST_KEY,
                    getViewLifecycleOwner(), (requestKey, result) -> {
                        if (result.getBoolean(ConfirmationDialogFragment.RESULT_CONFIRMED, false))
                        {
                            deleteSelectedProjects();
                        }
                    });

            projectWithMetadataViewModel.getShelfDeleteConfirmation()
                    .observe(getViewLifecycleOwner(), this::showDeleteProjectsDialog);

            restoreSelectionState(savedInstanceState);
        }
    }

    /** Re-enters multi-select mode after a configuration change (e.g. rotation). */
    private void restoreSelectionState(Bundle savedInstanceState)
    {
        if (savedInstanceState == null || projectAdapter == null)
        {
            return;
        }
        int[] savedIds = savedInstanceState.getIntArray(KEY_SELECTED_PROJECT_IDS);
        if (savedIds == null || savedIds.length == 0)
        {
            return;
        }
        List<Integer> ids = new ArrayList<Integer>(savedIds.length);
        for (int id : savedIds)
        {
            ids.add(id);
        }
        projectAdapter.restoreSelection(ids);
        selectionActionMode = ((AppCompatActivity) requireActivity())
                .startSupportActionMode(selectionActionModeCallback);
        if (selectionActionMode != null)
        {
            selectionActionMode.setTitle(getString(R.string.projects_selected_count, ids.size()));
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState)
    {
        super.onSaveInstanceState(outState);
        if (projectAdapter != null && projectAdapter.isInSelectionMode())
        {
            List<Integer> ids = projectAdapter.getSelectedIds();
            int[] arr = new int[ids.size()];
            for (int i = 0; i < ids.size(); i++)
            {
                arr[i] = ids.get(i);
            }
            outState.putIntArray(KEY_SELECTED_PROJECT_IDS, arr);
        }
    }
    
    private final ActionMode.Callback selectionActionModeCallback = new ActionMode.Callback()
    {
        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu)
        {
            mode.getMenuInflater().inflate(R.menu.project_selection_menu, menu);
            // The delete icon ships as a white glyph, which is invisible on the light
            // contextual-bar background. Tint it to colorOnSurface so it contrasts in
            // both light and dark themes.
            MenuItem deleteItem = menu.findItem(R.id.action_delete_selected);
            if (deleteItem != null && deleteItem.getIcon() != null)
            {
                Drawable icon = DrawableCompat.wrap(deleteItem.getIcon().mutate());
                int tint = MaterialColors.getColor(requireContext(),
                        com.google.android.material.R.attr.colorOnSurface, Color.BLACK);
                DrawableCompat.setTint(icon, tint);
                deleteItem.setIcon(icon);
            }
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu)
        {
            return false;
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item)
        {
            if (item.getItemId() == R.id.action_delete_selected)
            {
                confirmDeleteSelectedProjects();
                return true;
            }
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode)
        {
            // The bar was dismissed (X, back, or after a delete) — drop selection state.
            selectionActionMode = null;
            if (projectAdapter != null)
            {
                projectAdapter.clearSelection();
            }
        }
    };

    /**
     * The dialog names the projects it deletes (name, book file, scene count), so it is asked
     * for here and opened by {@link #showDeleteProjectsDialog} when those have been read.
     */
    private void confirmDeleteSelectedProjects()
    {
        if (projectAdapter == null || projectAdapter.getSelectedIds().isEmpty())
        {
            return;
        }
        // Named in shelf order (newest first), so the lines read as the cards do.
        List<Integer> ids = projectAdapter.getSelectedIds();
        Collections.sort(ids, Collections.reverseOrder());
        projectWithMetadataViewModel.requestShelfDeleteConfirmation(ids);
    }

    private void showDeleteProjectsDialog(@Nullable DeleteConfirmation confirmation)
    {
        if (confirmation == null)
        {
            return;
        }
        // One-shot: taken here, so a rotation does not reopen a dialog the user has closed.
        projectWithMetadataViewModel.consumeShelfDeleteConfirmation();
        if (projectAdapter == null || projectAdapter.getSelectedIds().isEmpty())
        {
            return;
        }
        // Delete removes what is selected when it is confirmed, so the dialog must name exactly
        // that: a selection that changed while the names were read is asked for again.
        if (!confirmation.names(projectAdapter.getSelectedIds()))
        {
            confirmDeleteSelectedProjects();
            return;
        }
        if (getChildFragmentManager().findFragmentByTag(DELETE_PROJECTS_DIALOG_TAG) != null)
        {
            return;
        }
        ConfirmationDialogFragment.newInstance(
                DELETE_PROJECTS_REQUEST_KEY,
                R.string.delete_projects_dialog_title,
                DeleteDialogMessage.build(getResources(), confirmation.summaries,
                        R.string.delete_projects_dialog_message),
                R.string.action_delete,
                R.string.action_cancel
        ).show(getChildFragmentManager(), DELETE_PROJECTS_DIALOG_TAG);
    }

    private void renderShelfSummary()
    {
        if (binding == null)
        {
            return;
        }
        boolean isEmpty = latestProjects.isEmpty();
        binding.shelfSummary.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        if (!isEmpty)
        {
            binding.shelfSummary.setText(shelfSummary(latestProjects, latestSummaries));
        }
    }

    /** "3 books · 1 need attention · 1 in progress · 1 processed" — zero counts left out. */
    private String shelfSummary(List<ProjectWithMetadata> projects, List<BlockStateSummary> summaries)
    {
        int attention = 0;
        int inProgress = 0;
        int processed = 0;
        for (ProjectWithMetadata p : projects)
        {
            switch (ShelfStatus.of(p.project.getId(), summaries).kind)
            {
                case ERROR: attention++; break;
                case PROCESSING:
                case IN_PROGRESS: inProgress++; break;
                case PROCESSED: processed++; break;
                default: break;
            }
        }
        StringBuilder sb = new StringBuilder(getResources().getQuantityString(
                R.plurals.shelf_summary_books, projects.size(), projects.size()));
        if (attention > 0)
        {
            sb.append(" · ").append(getString(R.string.shelf_summary_needs_attention, attention));
        }
        if (inProgress > 0)
        {
            sb.append(" · ").append(getString(R.string.shelf_summary_in_progress, inProgress));
        }
        if (processed > 0)
        {
            sb.append(" · ").append(getString(R.string.shelf_summary_processed, processed));
        }
        return sb.toString();
    }

    private void deleteSelectedProjects()
    {
        if (projectAdapter == null)
        {
            return;
        }
        // Read the selection at confirm-time (it is preserved across rotation), so the
        // deletion targets whatever is currently selected.
        final List<Integer> idsToDelete = projectAdapter.getSelectedIds();
        if (idsToDelete.isEmpty())
        {
            return;
        }
        // Deletion runs on the database executor; the projects LiveData refreshes the
        // list automatically once the rows are gone. Just close the contextual bar.
        projectWithMetadataViewModel.deleteProjectsWithMetadataByIds(idsToDelete, () -> {});
        if (selectionActionMode != null)
        {
            selectionActionMode.finish();
        }
    }

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        if (selectionActionMode != null)
        {
            selectionActionMode.finish();
            selectionActionMode = null;
        }
        projectAdapter = null;
        binding = null;
    }
}