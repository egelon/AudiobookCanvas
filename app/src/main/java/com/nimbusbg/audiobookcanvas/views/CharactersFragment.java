package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.view.ActionMode;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.MergeAppliedListener;
import com.nimbusbg.audiobookcanvas.data.local.MergeUndoRecord;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.databinding.CharactersFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.CharactersViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.CharactersViewModel;

import java.util.ArrayList;
import java.util.List;

public class CharactersFragment extends Fragment
{
    private CharactersFragmentBinding binding;
    private CharactersViewModel viewModel;
    private CharactersAdapter adapter;
    private int projectId;
    private ActionMode selectionActionMode;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        projectId = (getArguments() != null) ? getArguments().getInt("projectID") : -1;
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = CharactersFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);

        viewModel = new ViewModelProvider(
                NavHostFragment.findNavController(this).getViewModelStoreOwner(R.id.nav_graph),
                new CharactersViewModelFactory(requireActivity().getApplication(), projectId)
        ).get(CharactersViewModel.class);

        RecyclerView recyclerView = binding.charactersRecyclerView;
        // One column on phones, a card grid on unfolded foldables / tablets (res/values-w*/integers.xml)
        recyclerView.setLayoutManager(new GridLayoutManager(getActivity(), getResources().getInteger(R.integer.list_columns)));
        recyclerView.setHasFixedSize(true);

        adapter = new CharactersAdapter();
        recyclerView.setAdapter(adapter);

        adapter.setSelectionListener(new CharactersAdapter.SelectionListener()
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
                    if (selectionActionMode != null) { selectionActionMode.finish(); }
                }
                else if (selectionActionMode != null)
                {
                    selectionActionMode.setTitle(
                            getString(R.string.characters_selected_count, selectedCount));
                }
            }
        });

        viewModel.getRows().observe(getViewLifecycleOwner(), rows -> {
            adapter.setRows(rows);
            boolean isEmpty = (rows == null || rows.isEmpty());
            binding.charactersEmptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
            binding.charactersRecyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        });
    }

    private final ActionMode.Callback selectionActionModeCallback = new ActionMode.Callback()
    {
        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu)
        {
            mode.getMenuInflater().inflate(R.menu.characters_selection_menu, menu);
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item)
        {
            if (item.getItemId() == R.id.action_merge_selected)
            {
                promptSurvivorAndMerge();
                return true;
            }
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode)
        {
            selectionActionMode = null;
            if (adapter != null) { adapter.clearSelection(); }
        }
    };

    private void promptSurvivorAndMerge()
    {
        if (adapter == null) { return; }
        final List<StoryCharacter> selected = adapter.getSelectedCharacters();
        if (selected.size() < 2)
        {
            Toast.makeText(requireContext(), R.string.characters_merge_need_two,
                    Toast.LENGTH_SHORT).show();
            return;
        }

        final CharSequence[] names = new CharSequence[selected.size()];
        for (int i = 0; i < selected.size(); i++) { names[i] = selected.get(i).getName(); }
        final int[] chosen = { 0 }; // default survivor = first selected

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.merge_characters_dialog_title)
                .setSingleChoiceItems(names, 0, (dialog, which) -> chosen[0] = which)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_merge, (dialog, which) ->
                        performMerge(selected, chosen[0]))
                .show();
    }

    private void performMerge(List<StoryCharacter> selected, int survivorIndex)
    {
        StoryCharacter survivor = selected.get(survivorIndex);
        final int survivorId = survivor.getId();
        final List<Integer> loserIds = new ArrayList<>();
        for (int i = 0; i < selected.size(); i++)
        {
            if (i != survivorIndex) { loserIds.add(selected.get(i).getId()); }
        }

        viewModel.mergeSelectedCharacters(survivorId, loserIds, new MergeAppliedListener()
        {
            @Override
            public void onMergesApplied(List<MergeUndoRecord> undoRecords)
            {
                if (!isAdded()) { return; }
                requireActivity().runOnUiThread(() -> {
                    // LiveData refreshes the list automatically; just close selection.
                    if (selectionActionMode != null) { selectionActionMode.finish(); }
                });
            }

            @Override
            public void onError(String message)
            {
                if (!isAdded()) { return; }
                requireActivity().runOnUiThread(() ->
                        Toast.makeText(requireContext(),
                                String.valueOf(message), Toast.LENGTH_SHORT).show());
            }
        });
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
        adapter = null;
        binding = null;
    }
}
