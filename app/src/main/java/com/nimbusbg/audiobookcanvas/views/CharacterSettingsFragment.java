package com.nimbusbg.audiobookcanvas.views;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.TtsInitListener;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.data.local.relations.MetadataWithCharacters;
import com.nimbusbg.audiobookcanvas.databinding.CharacterSettingsFragmentBinding;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.CharacterSettingsViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.CharacterSettingsViewModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class CharacterSettingsFragment extends Fragment
{
    private CharacterSettingsFragmentBinding binding;
    private int projectId;
    
    private CharacterSettingsViewModel characterSettingsViewModel;
    
    private Map<String, String> voiceNamesMap;
    
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState)
    {
        binding = CharacterSettingsFragmentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        setHasOptionsMenu(false);
        super.onCreate(savedInstanceState);
    
        voiceNamesMap = new HashMap<>();
        
        if (getArguments() != null)
        {
            projectId = getArguments().getInt("projectID");
        }
        else
        {
            projectId = -1;
            Toast.makeText(requireActivity(), "Missing textblockID!", Toast.LENGTH_SHORT).show();
        }
    }
    
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState)
    {
        super.onViewCreated(view, savedInstanceState);
        characterSettingsViewModel = new ViewModelProvider(NavHostFragment.findNavController(this).getViewModelStoreOwner(R.id.nav_graph), new CharacterSettingsViewModelFactory(requireActivity().getApplication(), projectId)).get(CharacterSettingsViewModel.class);
        

        characterSettingsViewModel.getMetadataWithCharacters().observe(getViewLifecycleOwner(), new Observer<MetadataWithCharacters>()
        {
            @Override
            public void onChanged(MetadataWithCharacters metadataWithCharacters)
            {
                if(metadataWithCharacters != null)
                {
                    characterSettingsViewModel.waitForTTS(new TtsInitListener()
                    {
                        @Override
                        public void OnInitSuccess()
                        {
                            // TTS init is asynchronous; if the view was destroyed
                            // (e.g. a rotation while init was pending) bail out
                            // instead of touching a null binding / detached fragment.
                            if (!isAdded() || binding == null)
                            {
                                return;
                            }
                            // Exclude reconciliation-merged (tombstoned) characters so
                            // merged-away duplicates don't appear in voice assignment.
                            // (@Relation can't filter in SQL, so filter here.)
                            List<StoryCharacter> activeCharacters = new ArrayList<>();
                            for (StoryCharacter c : metadataWithCharacters.storyCharacters)
                            {
                                if (c.getMergedIntoId() == null)
                                {
                                    activeCharacters.add(c);
                                }
                            }
                            loadCharacters(activeCharacters);
                        }

                        @Override
                        public void OnInitFailure()
                        {
                            if (!isAdded())
                            {
                                return;
                            }
                            Toast.makeText(requireContext(), "Couldn't initialise TTS", Toast.LENGTH_LONG).show();
                        }
                    });
        
                }
            }
        });
        
        
        
        
        
        
        
    }
    
    private void mapVoiceNamesToFriendlyNames(ArrayList<String> allVoices)
    {
        for(String voice : allVoices)
        {
            switch (voice)
            {
                case "en-us-x-tpf-local" : {voiceNamesMap.put("en-us-x-tpf-local", "US Female 1"); break;}
                case "en-us-x-sfg-local" : {voiceNamesMap.put("en-us-x-sfg-local", "US Female 2"); break;}
                case "en-us-x-iob-local" : {voiceNamesMap.put("en-us-x-iob-local", "US Female 3"); break;}
                case "en-us-x-iom-local" : {voiceNamesMap.put("en-us-x-iom-local", "US Male 1"); break;}
                case "en-US-language"    : {voiceNamesMap.put("en-US-language"   , "US Female 4"); break;}
                case "en-us-x-tpd-local" : {voiceNamesMap.put("en-us-x-tpd-local", "US Male 2"); break;}
                case "en-us-x-iog-local" : {voiceNamesMap.put("en-us-x-iog-local", "US Female 5"); break;}
                case "en-us-x-tpc-local" : {voiceNamesMap.put("en-us-x-tpc-local", "US Female 6"); break;}
                case "en-us-x-iol-local" : {voiceNamesMap.put("en-us-x-iol-local", "US Male 3"); break;}
                case "en-gb-x-gba-local" : {voiceNamesMap.put("en-gb-x-gba-local", "UK Female 1"); break;}
                case "en-gb-x-rjs-local" : {voiceNamesMap.put("en-gb-x-rjs-local", "UK Male 1"); break;}
                case "en-gb-x-gbg-local" : {voiceNamesMap.put("en-gb-x-gbg-local", "UK Female 2"); break;}
                case "en-gb-x-gbd-local" : {voiceNamesMap.put("en-gb-x-gbd-local", "UK Male 2"); break;}
                case "en-gb-x-gbb-local" : {voiceNamesMap.put("en-gb-x-gbb-local", "UK Male 3"); break;}
                case "en-gb-x-gbc-local" : {voiceNamesMap.put("en-gb-x-gbc-local", "UK Female 3"); break;}
                case "en-GB-language"    : {voiceNamesMap.put("en-GB-language"   , "UK Male 4"); break;}
                case "bg-bg-x-ifk-network": {voiceNamesMap.put("bg-bg-x-ifk-network"   , "BG Female 1"); break;}
                case "bg-bg-language": {voiceNamesMap.put("bg-bg-language"   , "BG Female 2"); break;}
                case "bg-bg-x-ifk-local": {voiceNamesMap.put("bg-bg-x-ifk-local"   , "BG Female 3"); break;}
            }
        }
    }
    
    private String getKeyByValue(String value)
    {
        for (Map.Entry<String, String> entry : voiceNamesMap.entrySet())
        {
            if (entry.getValue().equals(value))
            {
                return entry.getKey();
            }
        }
        return null; // Return null if no key is found for the given value
    }

    private void loadCharacters(List<StoryCharacter> storyCharacters)
    {
        ArrayList<String> allVoices = characterSettingsViewModel.getExtendedEnglishVoices();
        mapVoiceNamesToFriendlyNames(allVoices);
        ArrayList<String> friendlyVoiceNames = new ArrayList<>();
        for(String voice : allVoices)
        {
            friendlyVoiceNames.add(voiceNamesMap.get(voice));
        }
    
        binding.characterSettingsLayout.removeAllViews();
        for (int i = 0; i < storyCharacters.size(); i++)
        {
            String currentVoice = storyCharacters.get(i).getVoice();
            
            
            View itemView = getLayoutInflater().inflate(R.layout.character_settings_item, binding.characterSettingsLayout, false);
            Spinner voicePicker = itemView.findViewById(R.id.characterSettingsVoice);
            TextView characterName = itemView.findViewById(R.id.characterSettingsName);
            Button playVoiceSampleButton = itemView.findViewById(R.id.playSampleVoiceBtn);
    
            // Attach all voices to the spinner
            ArrayAdapter<String> adapter = new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_item, friendlyVoiceNames);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            voicePicker.setAdapter(adapter);
            voicePicker.setTag(i);
            voicePicker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener()
            {
                boolean isSpinnerInitialSelected = true;
    
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id)
                {
                    if (isSpinnerInitialSelected)
                    {
                        isSpinnerInitialSelected = false;
                    } else
                    {
                        String selectedVoice = (String) parent.getItemAtPosition(position);
                        int selectedCharacterIndex = (int) parent.getTag();
                        StoryCharacter selectedCharacter = storyCharacters.get(selectedCharacterIndex);
                        // Here you can call your function using the selected item
                        characterSettingsViewModel.updateCharacterVoice(selectedCharacter.getName(), getKeyByValue(selectedVoice));
                    }
                }
    
                @Override
                public void onNothingSelected(AdapterView<?> adapterView)
                {
    
                }
            });
    
            // Set the pre-selected value for the spinner
            String friendlyCurrentVoice = voiceNamesMap.get(currentVoice);
            int currentVoiceId = adapter.getPosition(friendlyCurrentVoice);
            voicePicker.setSelection(currentVoiceId);
            int chipBackground = R.drawable.chip_voice_general;
            String gender = storyCharacters.get(i).getGender();
            if("male".equals(gender))
            {
                chipBackground = R.drawable.chip_voice_male;
            }
            else if("female".equals(gender))
            {
                chipBackground = R.drawable.chip_voice_female;
            }
            characterName.setBackgroundResource(chipBackground);
    
            // Set up the text view
            characterName.setText(storyCharacters.get(i).getName());
    
            playVoiceSampleButton.setOnClickListener(new View.OnClickListener()
            {
                @Override
                public void onClick(View view)
                {
                    //characterSettingsViewModel.playVoiceSampleForVoice(currentVoice);
                    characterSettingsViewModel.requestOnlineVoiceSampleText();
                }
            });
    
            // Add the view to the linear layout
            binding.characterSettingsLayout.addView(itemView);
        }
    }
    
    @Override
    public void onDestroyView()
    {
        // Do NOT destroy TTS here: this ViewModel is scoped to the nav graph and
        // survives rotation, so tearing the shared TTS engine down on every view
        // teardown causes churn/races. Teardown happens in the ViewModel's
        // onCleared() instead.
        super.onDestroyView();
        binding = null;
    }
}