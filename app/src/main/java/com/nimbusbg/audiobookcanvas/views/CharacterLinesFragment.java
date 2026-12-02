package com.nimbusbg.audiobookcanvas.views;

import android.content.res.ColorStateList;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.color.MaterialColors;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.LineTranslation;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.databinding.CharacterLinesFragmentBinding;
import com.nimbusbg.audiobookcanvas.util.CastColor;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.CharacterLinesViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.CharacterLinesViewModel;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class CharacterLinesFragment extends Fragment
{
    private CharacterLinesFragmentBinding binding;
    private int sceneId;
    private int projectId;
    
    private CharacterLinesViewModel characterLinesViewModel;

    private List<String> storyCharacterNames;
    // Guards against re-registering the (nested) TTS observer on every emission
    // of the project-metadata LiveData. Reset per view, so rotation re-arms it.
    private boolean ttsObserverRegistered = false;

    // The two observed streams combined by line id in populateList (display-only
    // translation, Phase 6): the last-seen scene lines and the active language's
    // translation rows keyed by line id. Either arriving re-renders the list.
    private List<CharacterLine> latestSceneLines;
    private Map<Integer, String> translationByLineId;

    // Previews the generated block audio. Created on play, released on stop /
    // completion / view teardown.
    private MediaPlayer audioPlayer;

    // The stage label's theme text color, captured before the first FAILED state
    // overrides it, so later stages can restore it.
    private ColorStateList defaultStageLabelColors;
    
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = CharacterLinesFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }
    
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        setHasOptionsMenu(false);
        super.onCreate(savedInstanceState);
    
        if (getArguments() != null)
        {
            sceneId = getArguments().getInt("sceneID");
            projectId = getArguments().getInt("projectID");
        }
        else
        {
            sceneId = -1;
            projectId = -1;
            Toast.makeText(requireActivity(), R.string.scene_review_missing_args, Toast.LENGTH_SHORT).show();
        }
    }
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
        characterLinesViewModel = new ViewModelProvider(this, new CharacterLinesViewModelFactory(requireActivity().getApplication(), sceneId, projectId)).get(CharacterLinesViewModel.class);
        storyCharacterNames = new ArrayList<String>();

        binding.generateAudioBtn.setVisibility(View.GONE);
        binding.generateAudioProgressBar.setVisibility(View.GONE);

        // Scene header + reviewed-button state, bound to the scene under review.
        characterLinesViewModel.getScene().observe(getViewLifecycleOwner(), scene -> {
            if (binding == null || scene == null) { return; }
            String description = scene.getDescription();
            binding.sceneDescription.setText(
                    description != null && !description.trim().isEmpty()
                            ? description
                            : getString(R.string.scene_description_placeholder));
            String primary = scene.getPrimaryAtmosphere();
            String secondary = scene.getSecondaryAtmosphere();
            boolean hasPrimary = primary != null && !primary.trim().isEmpty();
            boolean hasSecondary = secondary != null && !secondary.trim().isEmpty();
            if (hasPrimary || hasSecondary)
            {
                binding.sceneAtmospheres.setText(hasPrimary && hasSecondary
                        ? getString(R.string.scene_atmosphere_pair, primary, secondary)
                        : (hasPrimary ? primary : secondary));
                binding.sceneAtmospheres.setVisibility(View.VISIBLE);
            }
            else
            {
                binding.sceneAtmospheres.setVisibility(View.GONE);
            }
            String pov = scene.getPovCharacterName();
            if (pov != null && !pov.trim().isEmpty())
            {
                binding.scenePovLabel.setText(getString(R.string.scene_review_pov, pov));
                binding.scenePovLabel.setVisibility(View.VISIBLE);
            }
            else
            {
                binding.scenePovLabel.setVisibility(View.GONE);
            }
            boolean reviewed = "REVIEWED".equals(scene.getState());
            binding.markSceneReviewedBtn.setText(reviewed
                    ? R.string.scene_reviewed_btn_label
                    : R.string.mark_scene_reviewed_btn_label);
            binding.markSceneReviewedBtn.setEnabled(!reviewed);
        });

        // Display-only translated text (Phase 6): keep the active language's rows
        // keyed by line id and re-render the already-shown lines when they land.
        // A null emission (translation off / nothing translated) just hides the
        // secondary text.
        characterLinesViewModel.getSceneTranslations().observe(getViewLifecycleOwner(), translations -> {
            translationByLineId = null;
            if (translations != null)
            {
                translationByLineId = new HashMap<>();
                for (LineTranslation translation : translations)
                {
                    translationByLineId.put(translation.getLineId(), translation.getText());
                }
            }
            if (latestSceneLines != null && binding != null)
            {
                populateList(latestSceneLines, storyCharacterNames);
            }
        });

        // Review is the user's stored decision on the scene; the Room LiveData
        // re-emission flips the button to its "Reviewed ✓" state.
        binding.markSceneReviewedBtn.setOnClickListener(v ->
                characterLinesViewModel.setSceneReviewed());
        // Phase 4: the button drives the shared per-scene job chain (synthesize missing
        // content-addressed clips -> scene ambience -> bake). Progress and the stage
        // label arrive via the two ViewModel LiveData streams.
        binding.generateAudioBtn.setOnClickListener(v -> {
            binding.generateAudioProgressBar.setVisibility(View.VISIBLE);
            characterLinesViewModel.generateSceneAudio();
        });

        characterLinesViewModel.getSceneAudioProgress().observe(getViewLifecycleOwner(), fraction -> {
            if (fraction == null) { return; }
            updateProgressBar((int) (fraction * PROGRESS_MAX), null);
            if (fraction >= 1.0)
            {
                refreshPlayButton();
            }
        });

        binding.playAudioBtn.setVisibility(View.GONE);
        binding.playAudioBtn.setOnClickListener(v ->
        {
            if (audioPlayer != null && audioPlayer.isPlaying())
            {
                stopPlayback();
            }
            else
            {
                startPlayback();
            }
        });

        Log.d("CharacterLinesFragment", "Trying to observe tts status");
    
    
        characterLinesViewModel.getProjectMetadata().observe(getViewLifecycleOwner(), new Observer<ProjectWithMetadata>()
        {
            @Override
            public void onChanged(ProjectWithMetadata projectWithMetadata)
            {
                // Register the TTS-init observer exactly once, and only after the
                // project metadata is available (the ViewModel needs the loaded
                // language to start TTS). Registering it inside this onChanged
                // unconditionally previously added a new observer on every
                // emission, multiplying the loadAllCharacters() pipeline.
                if (projectWithMetadata == null || ttsObserverRegistered)
                {
                    return;
                }
                ttsObserverRegistered = true;
                characterLinesViewModel.getTtsInitStatus().observe(getViewLifecycleOwner(), isInitialized -> {
                    Log.d("CharacterLinesFragment", "getTtsInitStatus: " + isInitialized);
                    if (Boolean.TRUE.equals(isInitialized))
                    {
                        loadAllCharacters();
                    }
                });
            }
        });
        
        // (Phase 4) The old processedUtterances -> bakePageAudio auto-chain is gone:
        // the orchestrator owns synthesis + bake sequencing; this screen only renders
        // sceneAudioProgress (observed above) and the stage label (below).

        characterLinesViewModel.getGenerationStage().observe(getViewLifecycleOwner(), stage -> {
            if (binding == null || stage == null)
            {
                return;
            }
            if (defaultStageLabelColors == null)
            {
                defaultStageLabelColors = binding.generationStageLabel.getTextColors();
            }
            if (stage == CharacterLinesViewModel.GenerationStage.FAILED)
            {
                binding.generationStageLabel.setTextColor(
                        ContextCompat.getColor(requireContext(), R.color.textblock_error));
            }
            else
            {
                binding.generationStageLabel.setTextColor(defaultStageLabelColors);
            }
            binding.generationStageLabel.setText(stageLabelRes(stage));
            binding.generationStageLabel.setVisibility(View.VISIBLE);
        });

        // Why the last job baked no page ("ElevenLabs: out of credits"), under the stage label.
        characterLinesViewModel.getGenerationError().observe(getViewLifecycleOwner(), error -> {
            if (binding == null)
            {
                return;
            }
            binding.generationErrorText.setText(error);
            binding.generationErrorText.setVisibility(error != null ? View.VISIBLE : View.GONE);
        });

    }

    private static int stageLabelRes(CharacterLinesViewModel.GenerationStage stage)
    {
        switch (stage)
        {
            case CREATING_SOUNDS:
                return R.string.stage_creating_sounds;
            case GENERATING_LINES:
                return R.string.stage_generating_lines;
            case BAKING_AUDIO:
                return R.string.stage_baking;
            case EXPORTING:
                return R.string.stage_exporting;
            case DONE:
                return R.string.stage_done;
            case FAILED:
            default:
                return R.string.stage_failed;
        }
    }
    
    private void loadAllCharacters()
    {
        characterLinesViewModel.getAllCharacters().observe(getViewLifecycleOwner(), new Observer<List<StoryCharacter>>()
        {
            @Override
            public void onChanged(List<StoryCharacter> storyCharacters)
            {
                if(storyCharacters != null)
                {
                    // Rebuild from scratch: this Room LiveData can re-emit, and
                    // appending without clearing duplicated every name in the
                    // character spinners.
                    storyCharacterNames.clear();
                    for (StoryCharacter storyCharacter : storyCharacters)
                    {
                        storyCharacterNames.add(storyCharacter.getName());
                    }

                    loadCharacterLines();
                }
            }
        });
    }
    
    private void loadCharacterLines()
    {
        // Scene-keyed: the rows are whatever lines overlap the scene's byte span.
        // The generate/play controls stay hidden until Phase 4's per-scene pipeline.
        characterLinesViewModel.getSceneLines().observe(getViewLifecycleOwner(), new Observer<List<CharacterLine>>()
        {
            @Override
            public void onChanged(List<CharacterLine> lines)
            {
                if (lines == null) { return; }
                latestSceneLines = lines;
                populateList(lines, storyCharacterNames);
                // Phase 4: per-scene generation is live again.
                binding.generateAudioBtn.setVisibility(View.VISIBLE);
                // Reveal Play if this scene's page was already baked in a past session.
                refreshPlayButton();
            }
        });
    }
    
    private void populateList(List<CharacterLine> characterLines, List<String> characterNames)
    {
        CastColor.registerRoster(characterNames);
        binding.CharacterLineLayout.removeAllViews();
        for (CharacterLine line : characterLines)
        {
            View itemView = getLayoutInflater().inflate(R.layout.character_line_item, binding.CharacterLineLayout, false);
            Spinner spinner = itemView.findViewById(R.id.character_item_name);
            TextView textView = itemView.findViewById(R.id.character_item_line);

            // Set up the spinner with an ArrayAdapter; the collapsed view takes the
            // speaker's cast colour (on-container text on the container fill)
            ArrayAdapter<String> adapter = new ArrayAdapter<String>(getContext(), android.R.layout.simple_spinner_item, characterNames)
            {
                @NonNull
                @Override
                public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent)
                {
                    View view = super.getView(position, convertView, parent);
                    if (view instanceof TextView)
                    {
                        TextView label = (TextView) view;
                        label.setTextAppearance(R.style.TextAppearance_Audiobook_Label);
                        label.setTextColor(speakerOnContainer(getItem(position)));
                    }
                    return view;
                }
            };
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);

            spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener()
            {
                boolean isSpinnerInitialSelected = true;
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id)
                {
                    if (isSpinnerInitialSelected)
                    {
                        isSpinnerInitialSelected = false;
                    }
                    else
                    {
                        String selectedCharacter = (String) parent.getItemAtPosition(position);
                        applySpeakerColours(itemView, spinner, selectedCharacter);
                        // Reassign by the LINE's own identity (rows come from a scene-wide
                        // overlap query, so a positional index would be meaningless here).
                        characterLinesViewModel.updateCharacterForLine(selectedCharacter, line);
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> adapterView)
                {

                }
            });
        
            // Set the pre-selected value for the spinner
            int spinnerPosition = adapter.getPosition(line.getCharacterName());
            spinner.setSelection(spinnerPosition);

            applySpeakerColours(itemView, spinner, line.getCharacterName());

            // Set up the text view
            textView.setText(line.getLine());

            // The line's translation in the active language, under the original
            // (display-only, Phase 6) — hidden when there is no row for this line.
            TextView translationView = itemView.findViewById(R.id.character_item_translation);
            String translated = translationByLineId != null
                    ? translationByLineId.get(line.getId()) : null;
            if (translated != null && !translated.trim().isEmpty())
            {
                translationView.setText(translated);
                translationView.setVisibility(View.VISIBLE);
            }
            else
            {
                translationView.setVisibility(View.GONE);
            }

            // Add the view to the linear layout
            binding.CharacterLineLayout.addView(itemView);
        }
    }
    
    private static boolean isNarrator(String speaker)
    {
        return speaker == null || "Narrator".equalsIgnoreCase(speaker.trim());
    }

    /** Text colour on the speaker picker: the cast on-container, neutral for the Narrator. */
    private int speakerOnContainer(String speaker)
    {
        if (isNarrator(speaker))
        {
            return MaterialColors.getColor(requireContext(),
                    com.google.android.material.R.attr.colorOnSurface, 0);
        }
        return CastColor.onContainer(requireContext(), speaker);
    }

    /**
     * Cast-colour signature on one line row: avatar = solid/onSolid with initials,
     * picker = container/onContainer. The Narrator stays neutral (surface container,
     * no avatar colour) so characters' voices stand out from narration.
     */
    private void applySpeakerColours(View itemView, Spinner spinner, String speaker)
    {
        android.content.Context ctx = itemView.getContext();
        TextView avatar = itemView.findViewById(R.id.character_item_avatar);
        int fill;
        int ink;
        int avatarFill;
        int avatarInk;
        if (isNarrator(speaker))
        {
            fill = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHighest, 0);
            ink = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0);
            avatarFill = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHighest, 0);
            avatarInk = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, 0);
        }
        else
        {
            fill = CastColor.container(ctx, speaker);
            ink = CastColor.onContainer(ctx, speaker);
            avatarFill = CastColor.solid(ctx, speaker);
            avatarInk = CastColor.onSolid(ctx);
        }
        avatar.setText(isNarrator(speaker) ? "N" : CastColor.initials(speaker));
        avatar.setBackgroundTintList(ColorStateList.valueOf(avatarFill));
        avatar.setTextColor(avatarInk);

        if (spinner.getBackground() instanceof android.graphics.drawable.LayerDrawable)
        {
            android.graphics.drawable.LayerDrawable bg =
                    (android.graphics.drawable.LayerDrawable) spinner.getBackground().mutate();
            bg.getDrawable(0).mutate().setTint(fill);
            bg.getDrawable(1).mutate().setTint(ink);
        }
        View selected = spinner.getSelectedView();
        if (selected instanceof TextView)
        {
            ((TextView) selected).setTextColor(ink);
        }
    }

    /**
     * Safely updates the generate-audio progress bar from a (possibly background)
     * mixing callback. The audio mixing lives in the ViewModel, which survives
     * rotation, so these callbacks can fire after the view is destroyed: getActivity()
     * returns null for a detached fragment (no-op), and the binding null-check guards
     * the brief window before the new view exists. Colors are resolved via
     * ContextCompat instead of getResources() on a possibly-detached fragment.
     *
     * @param progressValue progress in the 0..10000 range
     * @param colorRes      optional background color resource, or null to leave it unchanged
     */
    /** Full range of the generation progress bar. */
    private static final int PROGRESS_MAX = 10000;
    /**
     * The bar tracks the WHOLE run end-to-end instead of restarting per stage: line
     * synthesis fills 0..this, the page bake (ambience render + decode/mix/encode +
     * export) fills the rest up to {@link #PROGRESS_MAX}.
     */
    private static final int SYNTHESIS_PROGRESS_MAX = 4000;

    private void updateProgressBar(int progressValue, Integer colorRes)
    {
        FragmentActivity activity = getActivity();
        if (activity == null)
        {
            return;
        }
        activity.runOnUiThread(() -> {
            if (binding == null)
            {
                return;
            }
            if (colorRes != null)
            {
                binding.generateAudioProgressBar.setBackgroundColor(ContextCompat.getColor(activity, colorRes));
            }
            binding.generateAudioProgressBar.setProgress(progressValue);
        });
    }

    /**
     * Shows the Play button only when the generated block audio actually exists on
     * disk (a non-empty file), otherwise keeps it hidden. Safe to call repeatedly.
     */
    private void refreshPlayButton()
    {
        if (binding == null)
        {
            return;
        }
        File audioFile = characterLinesViewModel.getGeneratedAudioFile();
        boolean ready = audioFile != null && audioFile.exists() && audioFile.length() > 0;
        binding.playAudioBtn.setVisibility(ready ? View.VISIBLE : View.GONE);
    }

    private void startPlayback()
    {
        File audioFile = characterLinesViewModel.getGeneratedAudioFile();
        if (audioFile == null || !audioFile.exists() || audioFile.length() == 0)
        {
            Toast.makeText(requireContext(), R.string.audio_not_generated_yet, Toast.LENGTH_SHORT).show();
            return;
        }
        stopPlayback(); // release any previous player before starting a new one
        try
        {
            audioPlayer = new MediaPlayer();
            audioPlayer.setDataSource(audioFile.getAbsolutePath());
            audioPlayer.setOnPreparedListener(mp ->
            {
                mp.start();
                setPlayButtonToStop();
            });
            audioPlayer.setOnCompletionListener(mp -> stopPlayback());
            audioPlayer.setOnErrorListener((mp, what, extra) ->
            {
                Log.e("CharacterLinesFragment", "MediaPlayer error: " + what + "/" + extra);
                stopPlayback();
                return true;
            });
            audioPlayer.prepareAsync();
        }
        catch (IOException | IllegalStateException e)
        {
            Log.e("CharacterLinesFragment", "playback failed: " + e.getMessage());
            Toast.makeText(requireContext(), R.string.audio_playback_failed, Toast.LENGTH_SHORT).show();
            releasePlayer();
            resetPlayButton();
        }
    }

    private void stopPlayback()
    {
        releasePlayer();
        resetPlayButton();
    }

    private void releasePlayer()
    {
        if (audioPlayer != null)
        {
            try
            {
                if (audioPlayer.isPlaying())
                {
                    audioPlayer.stop();
                }
            }
            catch (IllegalStateException ignored)
            {
                // player already in a terminal state; release below is enough
            }
            audioPlayer.release();
            audioPlayer = null;
        }
    }

    private void setPlayButtonToStop()
    {
        if (binding == null)
        {
            return;
        }
        binding.playAudioBtn.setText(R.string.stop_audio_btn_label);
        binding.playAudioBtn.setIconResource(R.drawable.ic_stop);
    }

    private void resetPlayButton()
    {
        if (binding == null)
        {
            return;
        }
        binding.playAudioBtn.setText(R.string.play_audio_btn_label);
        binding.playAudioBtn.setIconResource(R.drawable.ic_play_arrow);
    }

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        releasePlayer();
        binding = null;
    }
}
