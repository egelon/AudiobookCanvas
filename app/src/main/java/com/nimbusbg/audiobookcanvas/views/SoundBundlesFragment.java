package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.databinding.SoundBundlesFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodels.SoundBundlesViewModel;

public class SoundBundlesFragment extends Fragment
{
    private SoundBundlesFragmentBinding binding;
    private SoundBundlesViewModel viewModel;
    private SoundBundlesAdapter adapter;

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = SoundBundlesFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);

        viewModel = new ViewModelProvider(this).get(SoundBundlesViewModel.class);

        RecyclerView recyclerView = binding.soundBundlesRecyclerView;
        // One column on phones, a card grid on unfolded foldables / tablets (res/values-w*/integers.xml)
        recyclerView.setLayoutManager(new GridLayoutManager(getActivity(), getResources().getInteger(R.integer.list_columns)));
        recyclerView.setHasFixedSize(true);

        adapter = new SoundBundlesAdapter();
        recyclerView.setAdapter(adapter);

        adapter.setBuyClickListener(bundle -> viewModel.buy(requireActivity(), bundle));

        viewModel.getBundles().observe(getViewLifecycleOwner(), bundles -> {
            adapter.setBundles(bundles);
            // Re-query Play prices whenever the catalog changes (ownership flips
            // arrive through this same LiveData and don't need new prices, but the
            // query is cheap and keeps the map in step with the list).
            viewModel.loadPrices(bundles);
        });

        viewModel.getPricesBySku().observe(getViewLifecycleOwner(), prices ->
                adapter.setPrices(prices));

        viewModel.getBillingMessage().observe(getViewLifecycleOwner(), message -> {
            if (message != null)
            {
                Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
                viewModel.consumeBillingMessage();
            }
        });

        binding.restorePurchasesBtn.setOnClickListener(v ->
                viewModel.refreshEntitlements(true));

        // Silent entitlement sync on screen open, so ownership is current without
        // the user having to tap "Restore purchases".
        viewModel.refreshEntitlements(false);
    }

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        adapter = null;
        binding = null;
    }
}
