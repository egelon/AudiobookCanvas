package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.nimbusbg.audiobookcanvas.databinding.ReconciliationFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.ReconciliationViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.ReconciliationViewModel;

public class ReconciliationFragment extends Fragment
{
    private ReconciliationFragmentBinding binding;
    private ReconciliationViewModel viewModel;
    private final ReconciliationAdapter adapter = new ReconciliationAdapter();
    private int projectId;
    private int textblockId;
    private boolean popped = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        setHasOptionsMenu(false);
        super.onCreate(savedInstanceState);
        if (getArguments() != null)
        {
            projectId = getArguments().getInt("projectID");
            textblockId = getArguments().getInt("textblockID", -1);
        }
        else
        {
            projectId = -1;
            textblockId = -1;
        }

        // System Back == reject. Consume the event; the finished observer performs the pop.
        requireActivity().getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true)
        {
            @Override
            public void handleOnBackPressed()
            {
                viewModel.reject(); // no-op if already decided (e.g. Apply in flight)
            }
        });
    }

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = ReconciliationFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);

        viewModel = new ViewModelProvider(this,
                new ReconciliationViewModelFactory(requireActivity().getApplication(), projectId, textblockId))
                .get(ReconciliationViewModel.class);

        binding.reconciliationRecyclerView.setLayoutManager(new LinearLayoutManager(getActivity()));
        binding.reconciliationRecyclerView.setHasFixedSize(true);
        binding.reconciliationRecyclerView.setAdapter(adapter);

        binding.reconciliationApplyBtn.setEnabled(false);
        binding.reconciliationApplyBtn.setOnClickListener(v -> {
            binding.reconciliationApplyBtn.setEnabled(false);
            viewModel.applyAndFreeze(adapter.getApprovedMerges());
        });
        binding.reconciliationSkipBtn.setOnClickListener(v -> viewModel.reject());

        viewModel.getLoading().observe(getViewLifecycleOwner(), isLoading -> {
            if (binding == null) { return; }
            binding.reconciliationProgressBar.setVisibility(Boolean.TRUE.equals(isLoading) ? View.VISIBLE : View.GONE);
        });

        viewModel.getProposalsToReview().observe(getViewLifecycleOwner(), proposals -> {
            if (binding == null || proposals == null) { return; }
            adapter.setMerges(proposals);
            binding.reconciliationEmptyText.setVisibility(View.GONE);
            binding.reconciliationApplyBtn.setEnabled(true);
        });

        viewModel.getFinished().observe(getViewLifecycleOwner(), done -> {
            if (Boolean.TRUE.equals(done)) { popOnce(); }
        });

        viewModel.getError().observe(getViewLifecycleOwner(), msg -> {
            if (msg != null && isAdded())
            {
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show();
            }
        });

        viewModel.loadProposals();
    }

    private void popOnce()
    {
        if (popped || !isAdded() || getView() == null) { return; }
        popped = true;
        Navigation.findNavController(getView()).popBackStack();
    }

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        binding = null;
    }
}
