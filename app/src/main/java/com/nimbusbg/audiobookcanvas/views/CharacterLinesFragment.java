package com.nimbusbg.audiobookcanvas.views;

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

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.MixingProcessListener;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;
import com.nimbusbg.audiobookcanvas.databinding.CharacterLinesFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.CharacterLinesViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.CharacterLinesViewModel;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class CharacterLinesFragment extends Fragment
{
    private CharacterLinesFragmentBinding binding;
    private int textblockId;
    private int projectId;
    
    private CharacterLinesViewModel characterLinesViewModel;

    private List<String> storyCharacterNames;
    // Guards against re-registering the (nested) TTS observer on every emission
    // of the project-metadata LiveData. Reset per view, so rotation re-arms it.
    private boolean ttsObserverRegistered = false;

    // Previews the generated block audio. Created on play, released on stop /
    // completion / view teardown.
    private MediaPlayer audioPlayer;
    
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
            textblockId = getArguments().getInt("textblockID");
            projectId = getArguments().getInt("projectID");
            //Toast.makeText(requireActivity(), "textblockID: " + String.valueOf(textblockId), Toast.LENGTH_SHORT).show();
        }
        else
        {
            textblockId = -1;
            projectId = -1;
            Toast.makeText(requireActivity(), "Missing textblockID!", Toast.LENGTH_SHORT).show();
        }
    }
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
        characterLinesViewModel = new ViewModelProvider(this, new CharacterLinesViewModelFactory(requireActivity().getApplication(), textblockId, projectId)).get(CharacterLinesViewModel.class);
        storyCharacterNames = new ArrayList<String>();
    
        binding.generateAudioBtn.setVisibility(View.GONE);
        binding.generateAudioProgressBar.setVisibility(View.GONE);
        binding.generateAudioBtn.setOnClickListener(new View.OnClickListener()
                                                    {
                                                        @Override
                                                        public void onClick(View view)
                                                        {
                                                            binding.generateAudioProgressBar.setVisibility(View.VISIBLE);
                                                            characterLinesViewModel.recordAllCharacterLines(new MixingProcessListener()
                                                            {
                                                                @Override
                                                                public void onProgress(double progress)
                                                                {
                                                                    updateProgressBar((int) (progress * 10000), null);
                                                                }

                                                                @Override
                                                                public void onEnd()
                                                                {
                                                                    updateProgressBar(10000, null);
                                                                }

                                                                @Override
                                                                public void onError(String message)
                                                                {
                                                                    Log.e("CharacterLinesFragment", "Audio generation failed: " + message);
                                                                    updateProgressBar(0, R.color.textblock_error);
                                                                }
                                                            });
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
        
        characterLinesViewModel.getProcessedUtterances().observe(getViewLifecycleOwner(), processedUtterances ->{
            if (binding == null)
            {
                return;
            }
            int numCharacterLines = characterLinesViewModel.getNumCharacterLines();
            float progress = 0.0f;
            if(processedUtterances == numCharacterLines && numCharacterLines > 0)
            {
                binding.generateAudioProgressBar.setProgress(10000);
                characterLinesViewModel.combineVoices(new MixingProcessListener()
                {
                    @Override
                    public void onProgress(double progress)
                    {
                        // Runs on the audio-mixer background thread; the ViewModel
                        // (and thus this mixing job) survives rotation, so marshal
                        // to the UI thread and bail if the view is gone.
                        Log.d("CharacterLinesViewModel", "combineVoices progress: " + progress);
                        updateProgressBar((int) (progress * 10000), R.color.textblock_waiting_api);
                    }

                    @Override
                    public void onEnd()
                    {
                        updateProgressBar(10000, R.color.textblock_done);
                        characterLinesViewModel.setCurrentTextblockDone();
                    }

                    @Override
                    public void onError(String message)
                    {
                        Log.e("CharacterLinesFragment", "Stitching failed: " + message);
                        updateProgressBar(0, R.color.textblock_error);
                    }
                });
            }
            else
            {
                try
                {
                    progress = characterLinesViewModel.mapIntToFloatRange(processedUtterances, characterLinesViewModel.getNumCharacterLines());
                }
                catch (IllegalArgumentException e)
                {
                    Log.e("CharacterLinesViewModel", "recordAllCharacterLines, " + e.getMessage());
                }
                binding.generateAudioProgressBar.setProgress((int) (progress * 10000));
            }
        });
        
        characterLinesViewModel.getWavFilesStitched().observe(getViewLifecycleOwner(), areFilesStitched -> {
            if (binding == null)
            {
                return;
            }
            if(areFilesStitched)
            {
                Log.d("CharacterLinesFragment", "areFilesStitched: " + areFilesStitched);
                // The merged per-block audio file now exists on disk; allow previewing it.
                refreshPlayButton();
                characterLinesViewModel.addBackgroundMusic(new MixingProcessListener()
                {
                    @Override
                    public void onProgress(double progress)
                    {
                        updateProgressBar((int) (progress * 10000), null);
                    }

                    @Override
                    public void onEnd()
                    {
                        updateProgressBar(10000, R.color.textblock_done);
                        characterLinesViewModel.setCurrentTextblockDone();
                    }

                    @Override
                    public void onError(String message)
                    {
                        Log.e("CharacterLinesFragment", "Soundscape/publish mixing failed: " + message);
                        updateProgressBar(0, R.color.textblock_error);
                    }
                });
            }
            else
            {
                Log.d("CharacterLinesFragment", "Waiting to stitch files");
            }
        });
        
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
        characterLinesViewModel.getTextBlockWithData().observe(getViewLifecycleOwner(), new Observer<TextBlockWithData>()
        {
            @Override
            public void onChanged(TextBlockWithData textBlockWithData)
            {
                characterLinesViewModel.setNumCharacterLines(textBlockWithData.characterLines.size());
                populateList(textBlockWithData.characterLines, storyCharacterNames);
                binding.generateAudioBtn.setVisibility(View.VISIBLE);
                // Reveal Play if this block was already generated in a past session.
                refreshPlayButton();
            }
        });
    }
    
    private void populateList(List<CharacterLine> characterLines, List<String> characterNames)
    {
        binding.CharacterLineLayout.removeAllViews();
        int i=0;
        for (CharacterLine line : characterLines)
        {
            View itemView = getLayoutInflater().inflate(R.layout.character_line_item, binding.CharacterLineLayout, false);
            Spinner spinner = itemView.findViewById(R.id.character_item_name);
            TextView textView = itemView.findViewById(R.id.character_item_line);
        
            // Set up the spinner with an ArrayAdapter
            ArrayAdapter<String> adapter = new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_item, characterNames);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);
            spinner.setTag(i);
            i++;
    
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
                        int itemIndex = (int) parent.getTag();
                        // Here you can call your function using the selected item
                        characterLinesViewModel.updateCharacter(selectedCharacter, itemIndex, textblockId);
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
        
            // Set up the text view
            textView.setText(line.getLine());
        
            // Add the view to the linear layout
            binding.CharacterLineLayout.addView(itemView);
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
