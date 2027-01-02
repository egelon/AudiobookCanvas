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
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import com.google.android.material.chip.Chip;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.repository.ModelActivity;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator;
import com.nimbusbg.audiobookcanvas.data.repository.SoundGenActivity;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.util.ModelActivityText;
import com.nimbusbg.audiobookcanvas.util.PremiumFailureText;
import com.nimbusbg.audiobookcanvas.util.PremiumKeys;
import com.nimbusbg.audiobookcanvas.util.SoundGenActivityText;
import com.nimbusbg.audiobookcanvas.util.LocalChip;
import com.nimbusbg.audiobookcanvas.util.PhoneThermal;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithTextBlocks;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.data.local.entities.BlockState;
import com.nimbusbg.audiobookcanvas.databinding.TextPreparationFragmentBinding;
import com.nimbusbg.audiobookcanvas.util.CastColor;
import com.nimbusbg.audiobookcanvas.util.SceneReadiness;
import com.nimbusbg.audiobookcanvas.viewmodels.ProcessTextFileViewModel;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.ProcessTextFileViewModelFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TextPreparationFragment extends Fragment
{
    TextPreparationFragmentBinding binding;
    Context appActivityContext;
    int projectId;
    String textFileURI;
    ProcessTextFileViewModel processTextFileViewModel;
    final SceneAdapter sceneAdapter = new SceneAdapter();
    // View-lifecycle UI state. Reset on every onCreateView (a fresh fragment view),
    // which is exactly what we want: a single TTS observer is registered per view.
    private boolean ttsReady = false;
    private boolean ttsObserverRegistered = false;
    // Collapsed by default: the scene list is the screen's focus; the cast panel is a
    // tap away. (Field state survives rotation only via re-collapse — acceptable.)
    private boolean castExpanded = false;

    // Latest scenes + blocks cached so scene READINESS (derived, never stored:
    // "every chunk overlapping the scene's span is done") can be recomputed when
    // EITHER stream emits. Blocks also still drive the processing controls.
    private List<TextBlockWithData> latestBlocks = new ArrayList<>();
    private List<Scene> latestScenes = new ArrayList<>();
    private Set<Integer> readySceneIds = new HashSet<>();
    private Integer haltedIndex = null;
    // Automatic scene audio held back until the genre settles: the chunks needed (null when
    // nothing is held back) and the chunks processed, as the progress header counts them.
    @Nullable
    private Integer soundsDeferredUntilChunk = null;
    private int processedChunks = 0;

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

        RecyclerView scenesRecyclerView = binding.scenesRecyclerView;
        // One column on phones, a card grid on unfolded foldables / tablets (res/values-w*/integers.xml)
        scenesRecyclerView.setLayoutManager(new GridLayoutManager(getActivity(), getResources().getInteger(R.integer.list_columns)));
        scenesRecyclerView.setAdapter(sceneAdapter);

        // Only READY (extraction done over the scene's span) or already-REVIEWED
        // scenes open the review screen; a PENDING row explains itself with a toast.
        sceneAdapter.setOnSceneClickListener(scene -> {
            boolean openable = "REVIEWED".equals(scene.getState())
                    || readySceneIds.contains(scene.getId());
            if (!openable)
            {
                Toast.makeText(requireContext(),
                        R.string.scene_pending_toast, Toast.LENGTH_SHORT).show();
                return;
            }
            Bundle sceneReviewBundle = new Bundle();
            sceneReviewBundle.putInt("sceneID", scene.getId());
            sceneReviewBundle.putInt("projectID", projectId);
            Navigation.findNavController(getView()).navigate(R.id.actionProcessedTextBlockSelected, sceneReviewBundle);
        });

        // Collapsible "Cast so far" panel — starts collapsed; apply the current state
        // to the freshly inflated view (the XML default is expanded).
        binding.castChipGroup.setVisibility(castExpanded ? View.VISIBLE : View.GONE);
        binding.castPanelChevron.setImageResource(
                castExpanded ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_right);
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
            if (!processTextFileViewModel.startProcessing()) { return; }   // battery reserve: toast shown
            // Optimistic feedback; refreshProcessingControls() takes over on the next
            // Room emission once blocks flip to WAITING_RESPONSE.
            binding.enqueueBlocksBtn.setVisibility(View.GONE);
            binding.retryErrorBlocksBtn.setVisibility(View.GONE);
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
        });

        binding.retryErrorBlocksBtn.setOnClickListener(view12 -> {
            if (!processTextFileViewModel.retryErrorTextBlocks()) { return; }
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
            if (!processTextFileViewModel.retryErrorTextBlocks()) { return; }
            binding.stopProcessingBtn.setVisibility(View.VISIBLE);
        });

        observeViewModel();
        loadTextChunks();
    }

    private void observeViewModel()
    {
        // 1) Progress header.
        // The run's own counter is index-based (resume point / loop position), so it only
        // stands in until the chunk rows load; after that the header counts the persisted
        // chunk states — the same truth the scene list is derived from.
        processTextFileViewModel.getProgress().observe(getViewLifecycleOwner(), p -> {
            if (binding == null || p == null || !latestBlocks.isEmpty()) { return; }
            int processed = p.length > 0 ? p[0] : 0;
            int total = p.length > 1 ? p[1] : 0;
            renderProgress(processed, total);
        });

        processTextFileViewModel.getEtaMillis().observe(getViewLifecycleOwner(), eta -> {
            if (binding == null) { return; }
            binding.etaText.setText(formatEta(eta));
        });

        // 1b) What the analysis model is doing (free cloud / on-device): model loading, the chain
        //     step, and live token progress, ticking once a second so a slow step visibly moves.
        ModelActivity.get().observe(getViewLifecycleOwner(), this::renderModelActivity);
        modelTicker = new Runnable()
        {
            @Override
            public void run()
            {
                if (binding == null) { return; }
                renderModelActivity(ModelActivity.get().getValue());
                binding.getRoot().postDelayed(this, 1000);
            }
        };
        binding.getRoot().postDelayed(modelTicker, 1000);

        // 2) Cast-so-far panel (chips).
        processTextFileViewModel.getActiveCharacters().observe(getViewLifecycleOwner(), this::renderCast);

        // 3) Scene list — the review rows.
        processTextFileViewModel.getScenes().observe(getViewLifecycleOwner(), scenes -> {
            latestScenes = scenes != null ? scenes : new ArrayList<>();
            sceneAdapter.setScenes(latestScenes);
            binding.scenesEmptyText.setVisibility(latestScenes.isEmpty() ? View.VISIBLE : View.GONE);
            recomputeSceneReadiness();
            // A failed scene stores its error here, after an account-level failure paused its provider.
            renderPremiumPause();
        });

        // 3b) Per-row audio status: what each scene actively running on the audio chain is
        //     doing (bar + caption), and which ones wait for something else to finish.
        processTextFileViewModel.getSceneStatus().observe(getViewLifecycleOwner(), status -> {
            sceneAdapter.setSceneStatus(status);
            renderPremiumPause();
        });

        // 3c) Automatic audio held back until the book's genre settles: READY rows say so,
        //     with the header's chunk count (pushed again from renderProgress as it moves).
        processTextFileViewModel.getSoundsDeferredUntilChunk().observe(getViewLifecycleOwner(), settleChunks -> {
            soundsDeferredUntilChunk = settleChunks;
            sceneAdapter.setDeferredUntilChunk(soundsDeferredUntilChunk, processedChunks);
        });

        // 3d) The shared sound generator's card: what it is making or waiting for, for
        //     whichever scene (process-wide, like the analysis model's status above).
        SoundGenActivity.get().observe(getViewLifecycleOwner(), this::renderSoundGen);

        // 4) Chunk states — drive derived scene readiness + the processing controls.
        processTextFileViewModel.getTextBlocksWithData().observe(getViewLifecycleOwner(), blocks -> {
            latestBlocks = blocks != null ? blocks : new ArrayList<>();
            renderProgressFromBlocks();
            recomputeSceneReadiness();
        });

        // 5) Halt UI (chunk-level; retry lives on the banner, errored chunks are not rows).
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
        });
    }

    @Override
    public void onResume()
    {
        super.onResume();
        // The key may have been fixed (or the engine changed) in Settings meanwhile.
        renderPremiumPause();
    }

    /**
     * The premium pause banner: shown while a premium provider the current settings need is
     * paused for automatic generation ({@code SceneAudioOrchestrator.pausedProviderInUse}), saying
     * why and how it ends. A paused provider this book's settings do not use shows nothing.
     */
    private void renderPremiumPause()
    {
        if (binding == null) { return; }
        Context ctx = requireContext();
        PremiumKeys.Provider paused = SceneAudioOrchestrator.pausedProviderInUse(ctx);
        String reason = paused != null ? PremiumKeys.pausedReason(ctx, paused) : null;
        if (paused == null || reason == null)
        {
            binding.premiumPauseBanner.setVisibility(View.GONE);
            return;
        }
        binding.premiumPauseText.setText(PremiumFailureText.banner(ctx, paused, reason));
        binding.premiumPauseBanner.setVisibility(View.VISIBLE);
    }

    /** Header count from persisted chunk states: NOT_REVIEWED/REVIEWED both mean "done". */
    private Runnable modelTicker;

    private void renderModelActivity(ModelActivity.State s)
    {
        if (binding == null) { return; }
        // The on-device model heats the phone: show Android's heat level + the battery temperature.
        boolean local = LlmProviderPreferences.getProvider(requireContext()) == LlmProviderPreferences.Provider.LOCAL;
        binding.thermalText.setVisibility(local ? View.VISIBLE : View.GONE);
        if (local)
        {
            String last = LocalChip.lastPassage(requireContext());
            binding.thermalText.setText(PhoneThermal.describe(requireContext()) + (last == null ? "" : "\n" + last));
        }
        String headline = ModelActivityText.headline(requireContext(), s);
        boolean show = headline != null && LlmProviderPreferences.usesChain(requireContext());
        binding.modelActivityText.setVisibility(show ? View.VISIBLE : View.GONE);
        String detail = show ? ModelActivityText.detail(requireContext(), s) : null;
        binding.modelActivityDetail.setVisibility(detail != null ? View.VISIBLE : View.GONE);
        boolean busy = show && s.phase != ModelActivity.Phase.FAILED && s.phase != ModelActivity.Phase.MODEL_LOADED;
        if (!show)
        {
            binding.modelActivityProgress.setVisibility(View.GONE);
            return;
        }
        binding.modelActivityText.setText(headline);
        if (detail != null) { binding.modelActivityDetail.setText(detail); }
        float f = ModelActivityText.fraction(s);
        boolean indeterminate = f < 0;
        if (binding.modelActivityProgress.isIndeterminate() != indeterminate)
        {
            // Material indicators may not switch mode while shown.
            binding.modelActivityProgress.setVisibility(View.INVISIBLE);
            binding.modelActivityProgress.setIndeterminate(indeterminate);
        }
        if (!indeterminate)
        {
            binding.modelActivityProgress.setMax(1000);
            binding.modelActivityProgress.setProgressCompat(Math.round(f * 1000), true);
        }
        binding.modelActivityProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    /**
     * The sound generator's card, visible only while the generator is not idle. Its bar counts
     * the diffusion steps of the batch and just runs while there is nothing to count; a failure
     * has no bar.
     */
    private void renderSoundGen(SoundGenActivity.State s)
    {
        if (binding == null) { return; }
        String headline = SoundGenActivityText.headline(requireContext(), s);
        binding.soundGenCard.setVisibility(headline != null ? View.VISIBLE : View.GONE);
        if (headline == null) { return; }
        binding.soundGenHeadline.setText(headline);
        // The state names the scene by id; the row number is what the list shows.
        String detail = SoundGenActivityText.detail(requireContext(), s,
                processTextFileViewModel.runningSceneNumber(s.sceneId));
        binding.soundGenDetail.setText(detail);
        binding.soundGenDetail.setVisibility(detail != null ? View.VISIBLE : View.GONE);
        float f = SoundGenActivityText.fraction(s);
        boolean indeterminate = f < 0;
        if (binding.soundGenProgress.isIndeterminate() != indeterminate)
        {
            // Material indicators may not switch mode while shown.
            binding.soundGenProgress.setVisibility(View.INVISIBLE);
            binding.soundGenProgress.setIndeterminate(indeterminate);
        }
        if (!indeterminate)
        {
            binding.soundGenProgress.setMax(1000);
            binding.soundGenProgress.setProgressCompat(Math.round(f * 1000), true);
        }
        binding.soundGenProgress.setVisibility(
                s.phase != SoundGenActivity.Phase.FAILED ? View.VISIBLE : View.GONE);
    }

    private void renderProgressFromBlocks()
    {
        if (binding == null || latestBlocks.isEmpty()) { return; }
        int processed = 0;
        for (TextBlockWithData data : latestBlocks)
        {
            if (data == null || data.textBlock == null) { continue; }
            BlockState state = data.textBlock.getState();
            if (state == BlockState.NOT_REVIEWED || state == BlockState.REVIEWED)
            {
                processed++;
            }
        }
        renderProgress(processed, latestBlocks.size());
    }

    private void renderProgress(int processed, int total)
    {
        binding.processingProgressIndicator.setMax(Math.max(total, 1));
        binding.processingProgressIndicator.setProgress(processed);
        binding.progressCountText.setText(processed + " / " + total + " chunks processed");
        // Nothing left to estimate once every chunk is done.
        binding.etaText.setVisibility(total > 0 && processed >= total ? View.GONE : View.VISIBLE);
        // The same count tells the held-back rows how far the genre is from settled.
        processedChunks = processed;
        sceneAdapter.setDeferredUntilChunk(soundsDeferredUntilChunk, processedChunks);
    }

    /** Derives per-scene readiness from the latest scenes + chunk states and repaints. */
    private void recomputeSceneReadiness()
    {
        List<TextBlock> blocks = new ArrayList<>();
        for (TextBlockWithData data : latestBlocks)
        {
            if (data != null && data.textBlock != null)
            {
                blocks.add(data.textBlock);
            }
        }
        readySceneIds = SceneReadiness.readySceneIds(latestScenes, blocks);
        sceneAdapter.setReadyIds(readySceneIds);
    }

    private void renderCast(List<StoryCharacter> characters)
    {
        if (binding == null) { return; }
        List<StoryCharacter> cast = characters != null ? characters : new ArrayList<>();
        List<String> rosterNames = new ArrayList<>();
        for (StoryCharacter c : cast)
        {
            if (c != null) { rosterNames.add(c.getName()); }
        }
        CastColor.registerRoster(rosterNames);

        binding.castPanelTitle.setText("Cast so far · " + cast.size());

        // Rebuild the read-only chip group. The Narrator, when present, leads the
        // cast; everyone else keeps their order of appearance.
        List<StoryCharacter> ordered = CastColor.narratorFirst(cast, StoryCharacter::getName);
        binding.castChipGroup.removeAllViews();
        Context ctx = binding.castChipGroup.getContext();
        float chipPaddingPx = 6 * ctx.getResources().getDisplayMetrics().density;
        for (StoryCharacter c : ordered)
        {
            if (c == null) { continue; }
            Chip chip = new Chip(ctx);
            chip.setText(chipLabel(c));
            chip.setClickable(false);
            chip.setCheckable(false);
            // Cast colour: the same hue follows this character into line review
            chip.setChipBackgroundColor(ColorStateList.valueOf(
                    CastColor.container(ctx, c.getName())));
            chip.setTextColor(CastColor.onContainer(ctx, c.getName()));
            chip.setChipStrokeWidth(0f);
            // Read-only label, not a control: skip the 48dp touch-target insets that
            // otherwise double the gap between rows.
            chip.setEnsureMinTouchTargetSize(false);
            chip.setTextStartPadding(chipPaddingPx);
            chip.setTextEndPadding(chipPaddingPx);
            binding.castChipGroup.addView(chip);
        }
    }

    private String chipLabel(StoryCharacter c)
    {
        String gender = c.getGender();
        String symbol = null;
        if ("male".equals(gender)) { symbol = "♂"; }
        else if ("female".equals(gender)) { symbol = "♀"; }

        StringBuilder sb = new StringBuilder(c.getName());
        if (symbol != null)
        {
            sb.append(" ").append(symbol);
        }
        String age = c.getAge();
        if (age != null && !age.trim().isEmpty() && !"unknown".equalsIgnoreCase(age))
        {
            // No gender glyph to lean on: separate the age from the name.
            sb.append(symbol != null ? " " : " · ").append(age);
        }
        return sb.toString();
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

    // contentScroll is the whole screen on phones; the two-pane layout
    // (layout-w840dp) adds a supporting pane + divider beside it that load with it.
    private void setContentVisibility(int visibility)
    {
        binding.contentScroll.setVisibility(visibility);
        if (binding.supportingPane != null)
        {
            binding.supportingPane.setVisibility(visibility);
        }
        if (binding.paneDivider != null)
        {
            binding.paneDivider.setVisibility(visibility);
        }
    }

    private void toggleLoadingBarVisibility(int loadingBarVisibility)
    {
        binding.progressBar.setVisibility(loadingBarVisibility);
        binding.loadingText.setVisibility(loadingBarVisibility);
        if(loadingBarVisibility == View.GONE)
        {
            binding.loadingGroup.setVisibility(View.GONE);
            setContentVisibility(View.VISIBLE);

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
            setContentVisibility(View.GONE);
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
