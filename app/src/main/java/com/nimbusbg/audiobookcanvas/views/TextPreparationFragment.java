package com.nimbusbg.audiobookcanvas.views;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.android.material.chip.Chip;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.databinding.TextPreparationFragmentBinding;
import com.nimbusbg.audiobookcanvas.util.CastChangeEvent;
import com.nimbusbg.audiobookcanvas.viewmodels.ProcessTextFileViewModel;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.ProcessTextFileViewModelFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    private boolean castExpanded = true;

    // Latest data cached so the processed-chunk list can be re-filtered when the
    // halt state changes (an ERROR chunk is only surfaced while halted).
    private List<TextBlockWithData> latestBlocks = new ArrayList<>();
    private Integer haltedIndex = null;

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

        // The processing pass is a long chain of network calls on background executors.
        // If the screen locks, Android Doze cuts the radio/DNS and suspends the work
        // (seen as "Unable to resolve host"). Keep the screen on while this screen is
        // shown so an unattended run completes. (A foreground service is the proper fix
        // for running with the screen actually off.)
        view.setKeepScreenOn(true);

        // Android 13+ needs runtime permission to SHOW the foreground-service progress
        // notification. The service runs either way; this just makes the status visible.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED)
        {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4242);
        }

        appActivityContext = this.getActivity();

        processTextFileViewModel = new ViewModelProvider(NavHostFragment.findNavController(this).getViewModelStoreOwner(R.id.nav_graph), new ProcessTextFileViewModelFactory(requireActivity().getApplication(), projectId)).get(ProcessTextFileViewModel.class);

        toggleLoadingBarVisibility(View.VISIBLE);

        RecyclerView textBlocksRecyclerView = binding.textBlocksRecyclerView;
        textBlocksRecyclerView.setLayoutManager(new LinearLayoutManager(getActivity()));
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

        // Collapsible "Cast so far" panel.
        binding.castPanelHeader.setOnClickListener(v -> {
            castExpanded = !castExpanded;
            binding.castChipGroup.setVisibility(castExpanded ? View.VISIBLE : View.GONE);
            binding.castPanelChevron.setImageResource(
                    castExpanded ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_right);
        });

        binding.stopProcessingBtn.setVisibility(View.GONE);
        binding.enqueueBlocksBtn.setVisibility(View.GONE);
        binding.retryErrorBlocksBtn.setVisibility(View.GONE);

        binding.enqueueBlocksBtn.setOnClickListener(view1 -> {
            processTextFileViewModel.startProcessing();
            // Optimistic feedback; refreshProcessingControls() takes over on the next
            // Room emission once blocks flip to WAITING_RESPONSE.
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
        });

        binding.retryErrorBlocksBtn.setOnClickListener(view12 -> {
            processTextFileViewModel.retryErrorTextBlocks();
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
        });

        binding.stopProcessingBtn.setOnClickListener(view13 -> {
            processTextFileViewModel.stopCharacterRequests();
            // Hide Stop immediately; the Continue/Retry buttons are surfaced (only if
            // actually applicable) by refreshProcessingControls() once the cancelled
            // blocks settle back and the Room observer re-emits.
            binding.stopProcessingBtn.setVisibility(View.GONE);
        });

        // Halt banner retry: clear the halt, then re-drive the sequential pipeline.
        binding.haltRetryBtn.setOnClickListener(v -> {
            processTextFileViewModel.clearHalted();
            processTextFileViewModel.retryErrorTextBlocks();
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
        });

        observeViewModel();
        loadTextChunks();
    }

    private void observeViewModel()
    {
        // 1) Progress header.
        processTextFileViewModel.getProgress().observe(getViewLifecycleOwner(), p -> {
            if (binding == null || p == null) { return; }
            int processed = p.length > 0 ? p[0] : 0;
            int total = p.length > 1 ? p[1] : 0;
            binding.processingProgressIndicator.setMax(Math.max(total, 1));
            binding.processingProgressIndicator.setProgress(processed);
            binding.progressCountText.setText(processed + " / " + total + " chunks processed");
        });

        processTextFileViewModel.getEtaMillis().observe(getViewLifecycleOwner(), eta -> {
            if (binding == null) { return; }
            binding.etaText.setText(formatEta(eta));
        });

        // 2) Cast-so-far panel (chips) + adapter gender map.
        processTextFileViewModel.getActiveCharacters().observe(getViewLifecycleOwner(), this::renderCast);

        // 3) Cast-change feed.
        processTextFileViewModel.getCastFeed().observe(getViewLifecycleOwner(), this::renderFeed);

        // 4) Processed-chunk list (with attributed lines).
        processTextFileViewModel.getTextBlocksWithData().observe(getViewLifecycleOwner(), blocks -> {
            latestBlocks = blocks != null ? blocks : new ArrayList<>();
            submitFilteredBlocks();
        });

        // 5) Halt UI.
        processTextFileViewModel.getHalted().observe(getViewLifecycleOwner(), index -> {
            haltedIndex = index;
            if (binding == null) { return; }
            if (index != null)
            {
                binding.haltText.setText("Chunk " + index + " failed — Retry");
                binding.haltBanner.setVisibility(View.VISIBLE);
            }
            else
            {
                binding.haltBanner.setVisibility(View.GONE);
            }
            submitFilteredBlocks();
        });
    }

    private void renderCast(List<StoryCharacter> characters)
    {
        if (binding == null) { return; }
        List<StoryCharacter> cast = characters != null ? characters : new ArrayList<>();

        binding.castPanelTitle.setText("Cast so far · " + cast.size());

        // Feed the adapter a name -> gender map for speaker-label tinting.
        Map<String, String> genders = new HashMap<>();
        for (StoryCharacter c : cast)
        {
            if (c != null && c.getName() != null)
            {
                genders.put(c.getName(), c.getGender());
            }
        }
        textBlockAdapter.setActiveCast(genders);

        // Rebuild the read-only chip group.
        binding.castChipGroup.removeAllViews();
        Context ctx = binding.castChipGroup.getContext();
        for (StoryCharacter c : cast)
        {
            if (c == null) { continue; }
            Chip chip = new Chip(ctx);
            chip.setText(chipLabel(c));
            chip.setClickable(false);
            chip.setCheckable(false);
            chip.setChipBackgroundColor(ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, genderColor(c.getGender()))));
            binding.castChipGroup.addView(chip);
        }
    }

    private String chipLabel(StoryCharacter c)
    {
        String gender = c.getGender();
        String symbol;
        if ("male".equals(gender)) { symbol = "♂"; }
        else if ("female".equals(gender)) { symbol = "♀"; }
        else { symbol = "•"; }

        StringBuilder sb = new StringBuilder(c.getName()).append(" ").append(symbol);
        String age = c.getAge();
        if (age != null && !age.trim().isEmpty() && !"unknown".equalsIgnoreCase(age))
        {
            sb.append(" ").append(age);
        }
        return sb.toString();
    }

    private int genderColor(String gender)
    {
        if ("male".equals(gender)) { return R.color.voice_male_background; }
        if ("female".equals(gender)) { return R.color.voice_female_background; }
        return R.color.voice_general_background;
    }

    private void renderFeed(List<CastChangeEvent> events)
    {
        if (binding == null) { return; }
        binding.feedContainer.removeAllViews();
        if (events == null || events.isEmpty())
        {
            binding.feedSection.setVisibility(View.GONE);
            return;
        }
        binding.feedSection.setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(binding.feedContainer.getContext());
        for (CastChangeEvent e : events)
        {
            if (e == null) { continue; }
            TextView row = new TextView(binding.feedContainer.getContext());
            row.setText(e.describe());
            row.setTextAppearance(R.style.TextAppearance_Audiobook_BodyMuted);
            binding.feedContainer.addView(row);
        }
    }

    /** Shows only processed chunks (NOT_REVIEWED/REVIEWED), plus ERROR chunks while halted, newest-first. */
    private void submitFilteredBlocks()
    {
        List<TextBlockWithData> filtered = new ArrayList<>();
        for (TextBlockWithData data : latestBlocks)
        {
            if (data == null || data.textBlock == null) { continue; }
            BlockState state = data.textBlock.getState();
            boolean processed = state == BlockState.NOT_REVIEWED || state == BlockState.REVIEWED;
            boolean erroredAndHalted = state == BlockState.ERROR && haltedIndex != null;
            if (processed || erroredAndHalted)
            {
                filtered.add(data);
            }
        }
        // Most-recent first (descending block id).
        Collections.sort(filtered, (a, b) -> Integer.compare(b.textBlock.getId(), a.textBlock.getId()));
        textBlockAdapter.setTextBlocks(filtered);
    }

    private String formatEta(Long etaMillis)
    {
        if (etaMillis == null)
        {
            return "estimating…";
        }
        long totalSeconds = Math.max(0, etaMillis / 1000L);
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        if (minutes > 0)
        {
            return "~" + minutes + "m " + seconds + "s left";
        }
        return "~" + seconds + "s left";
    }

    private void loadTextChunks()
    {
        //drive the loading state + processing controls off the project/text-block states
        processTextFileViewModel.getProjectWithTextBlocks().observe(getViewLifecycleOwner(), new androidx.lifecycle.Observer<ProjectWithTextBlocks>()
        {
            @Override
            public void onChanged(@Nullable ProjectWithTextBlocks textBlockData)
            {
                if(textBlockData != null)
                {
                    toggleLoadingBarVisibility(View.GONE);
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
            binding.loadingGroup.setVisibility(View.GONE);
            binding.contentScroll.setVisibility(View.VISIBLE);

            // Register the TTS-init observer exactly once per view lifecycle.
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
            binding.loadingGroup.setVisibility(View.VISIBLE);
            binding.contentScroll.setVisibility(View.GONE);
            binding.stopProcessingBtn.setVisibility(View.GONE);
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
        }
    }

    /**
     * Derives the processing-control visibility from the actual text-block states.
     * Single source of truth, called on every Room emission, so the buttons stay
     * correct when processing finishes on its own and after a rotation:
     *  - Stop: shown only while at least one request is in flight (WAITING_RESPONSE).
     *  - Continue/Start: shown when idle and there are still unprocessed blocks.
     *  - Retry errors: shown when idle and at least one block failed.
     */
    private void refreshProcessingControls()
    {
        if (binding == null)
        {
            return;
        }
        boolean loaded = binding.contentScroll.getVisibility() == View.VISIBLE;
        if (!loaded)
        {
            binding.stopProcessingBtn.setVisibility(View.GONE);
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
