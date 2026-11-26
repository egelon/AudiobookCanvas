package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.databinding.FragmentTextChunkingBinding;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.TextChunkingViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.TextChunkingViewModel;

import java.util.List;

public class TextChunkingFragment extends Fragment
{
    FragmentTextChunkingBinding binding;
    int projectId;
    String textFileURI;
    
    
    private TextChunkingViewModel textChunkingViewModel;
    
    @Override
    public void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
    }
    
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = FragmentTextChunkingBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
    
        if (savedInstanceState != null)
        {
            projectId = savedInstanceState.getInt("projectID");
            textFileURI = savedInstanceState.getString("txtFileUri");
        }
        else if (getArguments() != null)
        {
            projectId = getArguments().getInt("projectID");
            textFileURI = getArguments().getString("txtFileUri");
        }
    
        // Capture the NavController up front (while the view is attached) so the
        // async cleanup callback below does not have to call getView()/requireActivity()
        // later, when the view may already be destroyed by a rotation.
        final NavController navController = NavHostFragment.findNavController(this);
        requireActivity().getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true /* enabled by default */)
        {
            @Override
            public void handleOnBackPressed()
            {
                textChunkingViewModel.cleanupProject(() -> {
                    if (!isAdded())
                    {
                        return;
                    }
                    requireActivity().runOnUiThread(() -> {
                        if (isAdded() && getView() != null)
                        {
                            navController.navigate(R.id.actionStopTextChunking);
                        }
                    });
                });
            }
        });

        textChunkingViewModel = new ViewModelProvider(this, new TextChunkingViewModelFactory(requireActivity().getApplication(), projectId, textFileURI)).get(TextChunkingViewModel.class);
    
    
        textChunkingViewModel.getTextFileLanguage();
        
        binding.loadingChunksText.setText(R.string.loading_text_loading_file);
        //load chunks into the database

        textChunkingViewModel.getExtractionError().observe(getViewLifecycleOwner(), message -> {
            if (message == null || binding == null)
            {
                return;
            }
            // Extraction failed (DRM, scanned/empty PDF, unsupported file). Show why
            // instead of spinning forever; the user can press back to pick another file.
            binding.chunkingProgressBar.setVisibility(View.GONE);
            binding.loadingChunksText.setText(message);
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show();
        });

        // A free cloud / on-device model detects the language: say what it is doing (loading the
        // on-device model takes a while) instead of a bare spinner. An extraction error wins.
        com.nimbusbg.audiobookcanvas.data.repository.ModelActivity.get().observe(getViewLifecycleOwner(), s -> {
            if (binding == null || textChunkingViewModel.getExtractionError().getValue() != null
                    || !com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.usesChain(requireContext()))
            {
                return;
            }
            String headline = com.nimbusbg.audiobookcanvas.util.ModelActivityText.headline(requireContext(), s);
            if (headline == null) { return; }
            String detail = com.nimbusbg.audiobookcanvas.util.ModelActivityText.detail(requireContext(), s);
            binding.loadingChunksText.setText(detail != null ? headline + "\n" + detail : headline);
        });
        
    
        textChunkingViewModel.getTextBlocksByProjectId(projectId).observe(getViewLifecycleOwner(), new Observer<List<TextBlock>>()
        {
            @Override
            public void onChanged(List<TextBlock> textBlocks)
            {
                if(textBlocks != null && !textBlocks.isEmpty() && textChunkingViewModel.areTextBlocksInserted()
                        && !textChunkingViewModel.hasNavigatedToProcessing())
                {
                        // Mark navigation as done first: this LiveData re-delivers its
                        // cached non-empty list to the new observer after a rotation,
                        // which would otherwise navigate a second time (and can crash
                        // if we are no longer on this destination).
                        textChunkingViewModel.setNavigatedToProcessing(true);

                        //navigate to the text processing fragment
                        Bundle bundle = new Bundle();
                        bundle.putInt("projectID", projectId);
                        bundle.putBoolean("isNewProject", false);
                        bundle.putString("txtFileUri", textFileURI);
                        Navigation.findNavController(getView()).navigate(R.id.actionTextChunked, bundle);

                }
            }
        });
        
    }
    
    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("projectID", projectId);
        outState.putString("txtFileUri", textFileURI);
    }
    
    
    
    
    
    
    
    
    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        binding = null;
    }
    
    @Override
    public void onStop()
    {
        super.onStop();
    }
}