package com.nimbusbg.audiobookcanvas.views;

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
                                                            });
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

    @Override
    public void onDestroyView()
    {
        super.onDestroyView();
        binding = null;
    }
}
