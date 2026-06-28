package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.databinding.TextPreparationFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodels.ProcessTextFileViewModel;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.ProcessTextFileViewModelFactory;

public class TextPreparationFragment extends Fragment
{
    TextPreparationFragmentBinding binding;
    Context appActivityContext;
    int projectId;
    String textFileURI;
    ProcessTextFileViewModel processTextFileViewModel;
    final TextBlockAdapter textBlockAdapter = new TextBlockAdapter();
    // View-lifecycle UI state. Reset on every onCreateView (a fresh fragment view),
    // which is exactly what we want: a single TTS observer is registered per view.
    private boolean ttsReady = false;
    private boolean ttsObserverRegistered = false;
    private boolean buildingCast = false;
    
    @Override
    public void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);

        // Read arguments once and guard before dereferencing (the previous code
        // called getArguments().getInt(...) before the null check).
        Bundle args = getArguments();
        if (args != null)
        {
            projectId = args.getInt("projectID");
            textFileURI = args.getString("txtFileUri");
        }

        final Bundle navigateBackBundle = new Bundle();
        navigateBackBundle.putInt("projectID", projectId);
        navigateBackBundle.putBoolean("isNewProject", false);
        navigateBackBundle.putString("txtFileUri", textFileURI);

        requireActivity().getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true /* enabled by default */)
        {
            @Override
            public void handleOnBackPressed()
            {
                // Genuine navigation away from the processing screen: cancel the
                // in-flight requests here. This MUST NOT live in onDestroyView,
                // which also runs on rotation and would silently abort processing.
                processTextFileViewModel.stopCharacterRequests();
                processTextFileViewModel.destroyTTS();
                Navigation.findNavController(getView()).navigate(R.id.actionBackFromTextProcessing, navigateBackBundle);
            }
        });
    }
    
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = TextPreparationFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
    
        appActivityContext = this.getActivity();
    
        processTextFileViewModel = new ViewModelProvider(NavHostFragment.findNavController(this).getViewModelStoreOwner(R.id.nav_graph), new ProcessTextFileViewModelFactory(requireActivity().getApplication(), projectId)).get(ProcessTextFileViewModel.class);

        processTextFileViewModel.getBuildingCastStatus().observe(getViewLifecycleOwner(), building -> {
            buildingCast = building != null && building;
            if (binding != null)
            {
                binding.buildingCastOverlay.setVisibility(buildingCast ? View.VISIBLE : View.GONE);
            }
            refreshProcessingControls();
        });

        processTextFileViewModel.getPass1Complete().observe(getViewLifecycleOwner(), done -> {
            if (Boolean.TRUE.equals(done) && getView() != null)
            {
                Bundle bundle = new Bundle();
                bundle.putInt("projectID", projectId);
                Navigation.findNavController(getView()).navigate(R.id.actionStartReconciliation, bundle);
                // Reset the event so the replayed LiveData value can't re-navigate on return.
                processTextFileViewModel.clearPass1Complete();
            }
        });

        toggleLoadingBarVisibility(View.VISIBLE);
    
        RecyclerView textBlocksRecyclerView = binding.textBlocksRecyclerView;
        textBlocksRecyclerView.setLayoutManager(new LinearLayoutManager(getActivity()));
        textBlocksRecyclerView.setHasFixedSize(true);
    
        textBlocksRecyclerView.setAdapter(textBlockAdapter);
    
        textBlockAdapter.setOnTextBlockClickListener(new TextBlockAdapter.OnTextBlockClickListener()
        {
            @Override
            public void onTextBlockClicked(TextBlock textBlock)
            {
                switch(textBlock.getState())
                {
                    case NOT_REVIEWED:
                    case REVIEWED:
                    {
                        Bundle textBlockReviewBundle = new Bundle();
                        textBlockReviewBundle.putInt("textblockID", textBlock.getId());
                        textBlockReviewBundle.putInt("projectID", projectId);
                        Navigation.findNavController(getView()).navigate(R.id.actionProcessedTextBlockSelected, textBlockReviewBundle);
                        break;
                    }
                    case NOT_REQUESTED:
                    case WAITING_RESPONSE:
                    case ERROR:
                    default:
                    {
                        break;
                    }
                }
            }
        });
    
        binding.stopProcessingBtn.setVisibility(View.GONE);
        binding.enqueueBlocksBtn.setVisibility(View.GONE);
        binding.retryErrorBlocksBtn.setVisibility(View.GONE);
    
        binding.enqueueBlocksBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                processTextFileViewModel.startProcessing();
                // Optimistic feedback; refreshProcessingControls() takes over on the next
                // Room emission once blocks flip to WAITING_RESPONSE.
                binding.enqueueBlocksBtn.setVisibility(View.GONE);
                binding.retryErrorBlocksBtn.setVisibility(View.GONE);
                binding.stopProcessingBtn.setVisibility(View.VISIBLE);
            }
        });

        binding.retryErrorBlocksBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                processTextFileViewModel.retryErrorTextBlocks();
                binding.enqueueBlocksBtn.setVisibility(View.GONE);
                binding.retryErrorBlocksBtn.setVisibility(View.GONE);
                binding.stopProcessingBtn.setVisibility(View.VISIBLE);
            }
        });

        binding.stopProcessingBtn.setOnClickListener(new View.OnClickListener()
        {
            @Override
            public void onClick(View view)
            {
                processTextFileViewModel.stopCharacterRequests();
                // Hide Stop immediately; the Continue/Retry buttons are surfaced (only if
                // actually applicable) by refreshProcessingControls() once the cancelled
                // blocks settle back and the Room observer re-emits.
                binding.stopProcessingBtn.setVisibility(View.GONE);
            }
        });
        
        loadTextChunks();
    }
    
    private void loadTextChunks()
    {
        //load all projects into the recycler view
        processTextFileViewModel.getProjectWithTextBlocks().observe(getViewLifecycleOwner(), new Observer<ProjectWithTextBlocks>()
        {
            @Override
            public void onChanged(@Nullable ProjectWithTextBlocks textBlockData)
            {
                if(textBlockData != null)
                {
                    // Update your UI here.
                    toggleLoadingBarVisibility(View.GONE);
                    //update the recycler view
                    //TODO: and here we would start a background worker to query the text blocks in parallel?
    
                    textBlockAdapter.setTextBlocks(textBlockData);
                }
            }
        });
    }
    
    private void toggleLoadingBarVisibility(int loadingBarVisibility)
    {
        binding.progressBar.setVisibility(loadingBarVisibility);
        binding.loadingText.setVisibility(loadingBarVisibility);
        if(loadingBarVisibility == View.GONE)
        {
            binding.textBlocksRecyclerView.setVisibility(View.VISIBLE);

            // Register the TTS-init observer exactly once per view lifecycle.
            // Previously this observe() ran on every Room emission (this method is
            // called from the data observer), stacking a new observer each time.
            // It is registered here (after the project data is loaded) so the
            // ViewModel's getTtsInitStatus() side-effect can safely read the
            // already-loaded language.
            if (!ttsObserverRegistered)
            {
                ttsObserverRegistered = true;
                processTextFileViewModel.getTtsInitStatus().observe(getViewLifecycleOwner(), isInitialized -> {
                    ttsReady = isInitialized != null && isInitialized;
                    refreshProcessingControls();
                });
            }
            refreshProcessingControls();
        }
        else if(loadingBarVisibility == View.VISIBLE)
        {
            binding.textBlocksRecyclerView.setVisibility(View.GONE);
            binding.stopProcessingBtn.setVisibility(View.GONE);
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
        }
    }

    /**
     * Derives the processing-control visibility from the actual text-block states
     * rather than from whatever the click handlers last left the views in. This is
     * the single source of truth, called on every Room emission, so the buttons stay
     * correct when processing finishes on its own and after a rotation:
     *  - Stop: shown only while at least one request is in flight (WAITING_RESPONSE).
     *  - Continue: shown when idle and there are still unprocessed blocks.
     *  - Retry errors: shown when idle and at least one block failed.
     */
    private void refreshProcessingControls()
    {
        if (binding == null)
        {
            return;
        }
        boolean loaded = binding.progressBar.getVisibility() == View.GONE;
        if (!loaded)
        {
            binding.stopProcessingBtn.setVisibility(View.GONE);
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
            return;
        }

        if (buildingCast)
        {
            // Pass 1 in flight: blocks stay NOT_REQUESTED (no Room emission), so this
            // method is driven by the buildingCast observer. Show only Stop.
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
            return;
        }

        boolean hasWaiting = false;
        boolean hasUnprocessed = false;
        boolean hasErrors = false;
        boolean hasProcessed = false;
        ProjectWithTextBlocks data = processTextFileViewModel.getProjectWithTextBlocks().getValue();
        if (data != null && data.textBlocks != null)
        {
            for (TextBlock block : data.textBlocks)
            {
                switch (block.getState())
                {
                    case WAITING_RESPONSE: hasWaiting = true; break;
                    case NOT_REQUESTED: hasUnprocessed = true; break;
                    case ERROR: hasErrors = true; break;
                    case NOT_REVIEWED:
                    case REVIEWED: hasProcessed = true; break;
                    default: break;
                }
            }
        }

        if (hasWaiting)
        {
            // A request is still in flight — processing is active.
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
        }
        else
        {
            binding.stopProcessingBtn.setVisibility(View.GONE);
            binding.enqueueBlocksBtn.setText(hasProcessed
                    ? R.string.continue_processing_btn_label
                    : R.string.enqueue_blocks_btn);
            binding.enqueueBlocksBtn.setVisibility(ttsReady && hasUnprocessed ? View.VISIBLE : View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(ttsReady && hasErrors ? View.VISIBLE : View.GONE);
        }
    }

    @Override
    public void onResume()
    {
        super.onResume();
        // If we just returned from reconciliation with a frozen roster, start Pass 2 (once).
        // No-op on a normal resume (awaitingReconciliation == false), and no-op if the user
        // rejected (roster still unfrozen). Guarded inside the ViewModel against double-start.
        if (processTextFileViewModel != null)
        {
            processTextFileViewModel.startPass2IfFrozen();
        }
    }

    @Override
    public void onDestroyView()
    {
        // Do NOT cancel requests here: onDestroyView runs on every rotation and
        // the nav-graph-scoped ViewModel is meant to keep the work running.
        // Cancellation happens on genuine back navigation (the OnBackPressedCallback
        // in onCreate) and in ProcessTextFileViewModel.onCleared().
        super.onDestroyView();
        binding = null;
    }
}