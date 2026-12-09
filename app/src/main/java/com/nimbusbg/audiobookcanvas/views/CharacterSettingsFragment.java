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
import com.nimbusbg.audiobookcanvas.util.CastColor;
import com.nimbusbg.audiobookcanvas.util.ElevenLabsVoices;
import com.nimbusbg.audiobookcanvas.util.BgTtsVoices;
import com.nimbusbg.audiobookcanvas.util.KittenVoices;
import com.nimbusbg.audiobookcanvas.util.SonioxVoices;
import com.nimbusbg.audiobookcanvas.util.SupertonicVoices;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences;
import com.nimbusbg.audiobookcanvas.util.VoicePreferences.VoiceMode;
import com.nimbusbg.audiobookcanvas.viewmodelfactories.CharacterSettingsViewModelFactory;
import com.nimbusbg.audiobookcanvas.viewmodels.CharacterSettingsViewModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class CharacterSettingsFragment extends Fragment
{
    private CharacterSettingsFragmentBinding binding;
    private int projectId;
    
    private CharacterSettingsViewModel characterSettingsViewModel;

    private Map<String, String> voiceNamesMap;
    // True when any scene is first-person (POV redirect active) — locks the Narrator row.
    private boolean narratorPovLocked = false;
    // Cached so a late-arriving POV flag can rebuild the (idempotent) row list.
    private List<StoryCharacter> lastLoadedCharacters;

    // Reused to play back OpenAI voice samples (on-device previews go straight
    // through the TTS engine and never touch this player). Released in onDestroyView.
    private MediaPlayer samplePlayer;
    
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

        // First-person books lock the Narrator's picker: narration is voiced by each
        // scene's POV character (dynamic redirect at synthesis time), so a hand-picked
        // narrator voice would only apply to third-person scenes and mislead. Rebuild
        // the rows when the flag flips (the row list is idempotent).
        characterSettingsViewModel.getPovSceneCount().observe(getViewLifecycleOwner(), count -> {
            boolean locked = count != null && count > 0;
            if (locked != narratorPovLocked)
            {
                narratorPovLocked = locked;
                if (lastLoadedCharacters != null && binding != null)
                {
                    loadCharacters(lastLoadedCharacters);
                }
            }
        });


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

        // OpenAI, Supertonic, Kitten, Soniox and ElevenLabs previews come back as a synthesized
        // file path; play it on arrival.
        characterSettingsViewModel.getSampleReady().observe(getViewLifecycleOwner(), new Observer<String>()
        {
            @Override
            public void onChanged(String samplePath)
            {
                if (samplePath != null)
                {
                    playSampleFile(samplePath);
                }
            }
        });

        // A Kitten preview that couldn't play (model not ready / synthesis failed), or a premium
        // preview the provider refused (no key, rejected key, no credits…).
        characterSettingsViewModel.getPreviewError().observe(getViewLifecycleOwner(), messageRes -> {
            if (messageRes != null)
            {
                Toast.makeText(requireContext(), messageRes, Toast.LENGTH_SHORT).show();
                characterSettingsViewModel.clearPreviewError();
            }
        });
    }

    /**
     * Plays an OpenAI voice-sample file via a freshly created {@link MediaPlayer},
     * releasing any previous one. The player is released again on completion/error.
     */
    private void playSampleFile(String path)
    {
        try
        {
            if (samplePlayer != null)
            {
                samplePlayer.release();
                samplePlayer = null;
            }
            samplePlayer = new MediaPlayer();
            samplePlayer.setDataSource(path);
            samplePlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener()
            {
                @Override
                public void onPrepared(MediaPlayer mp)
                {
                    mp.start();
                }
            });
            samplePlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener()
            {
                @Override
                public void onCompletion(MediaPlayer mp)
                {
                    mp.release();
                    if (samplePlayer == mp)
                    {
                        samplePlayer = null;
                    }
                }
            });
            samplePlayer.setOnErrorListener(new MediaPlayer.OnErrorListener()
            {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra)
                {
                    mp.release();
                    if (samplePlayer == mp)
                    {
                        samplePlayer = null;
                    }
                    return true;
                }
            });
            samplePlayer.prepareAsync();
        }
        catch (Exception e)
        {
            Log.e("CharacterSettings", "Couldn't play voice sample", e);
            if (samplePlayer != null)
            {
                samplePlayer.release();
                samplePlayer = null;
            }
        }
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

    private void loadCharacters(List<StoryCharacter> characters)
    {
        // The Narrator, when present, leads the list. Every row below indexes THIS
        // reordered list, so positions and characters stay paired.
        List<StoryCharacter> storyCharacters = CastColor.narratorFirst(characters, StoryCharacter::getName);
        lastLoadedCharacters = storyCharacters;
        List<String> rosterNames = new ArrayList<>();
        if (storyCharacters != null)
        {
            for (StoryCharacter c : storyCharacters)
            {
                rosterNames.add(c.getName());
            }
        }
        CastColor.registerRoster(rosterNames);
        VoiceMode voiceMode = characterSettingsViewModel.getVoiceMode();

        // Build the spinner contents and bidirectional friendly<->voiceId maps for
        // the CURRENT mode. We keep these local (the OpenAI set must NOT pollute the
        // built-in voiceNamesMap used for on-device lookups).
        final ArrayList<String> displayNames = new ArrayList<>();
        final Map<String, String> displayToVoiceId = new HashMap<>();
        final Map<String, String> voiceIdToDisplay = new HashMap<>();
        String defaultDisplay = null;

        if (voiceMode == VoiceMode.OPENAI)
        {
            for (String voice : characterSettingsViewModel.getOpenAiVoices())
            {
                String friendly = capitalize(voice);
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            defaultDisplay = voiceIdToDisplay.get(VoicePreferences.defaultOpenAiVoice());
            if (defaultDisplay == null && !displayNames.isEmpty())
            {
                defaultDisplay = displayNames.get(0);
            }
        }
        else if (voiceMode == VoiceMode.LOCAL_NEURAL)
        {
            for (String voice : characterSettingsViewModel.getSupertonicVoices())
            {
                String friendly = SupertonicVoices.displayName(voice);
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            defaultDisplay = voiceIdToDisplay.get(SupertonicVoices.NARRATOR_VOICE);
        }
        else if (voiceMode == VoiceMode.KITTEN)
        {
            for (String voice : characterSettingsViewModel.getKittenVoices())
            {
                String friendly = KittenVoices.displayName(voice);
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            defaultDisplay = voiceIdToDisplay.get(KittenVoices.NARRATOR_VOICE);
        }
        else if (voiceMode == VoiceMode.BG_NEURAL)
        {
            for (String voice : characterSettingsViewModel.getBgVoices())
            {
                String friendly = BgTtsVoices.displayName(voice);
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            defaultDisplay = voiceIdToDisplay.get(BgTtsVoices.NARRATOR_VOICE);
        }
        else if (voiceMode == VoiceMode.SONIOX)
        {
            for (String voice : characterSettingsViewModel.getSonioxVoices())
            {
                String friendly = SonioxVoices.displayName(voice);
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            defaultDisplay = voiceIdToDisplay.get(SonioxVoices.NARRATOR_VOICE);
        }
        else if (voiceMode == VoiceMode.ELEVENLABS)
        {
            for (String voice : characterSettingsViewModel.getElevenLabsVoices())
            {
                String friendly = ElevenLabsVoices.displayName(voice);
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            defaultDisplay = voiceIdToDisplay.get(ElevenLabsVoices.NARRATOR_VOICE);
        }
        else // ON_DEVICE
        {
            ArrayList<String> allVoices = characterSettingsViewModel.getExtendedEnglishVoices();
            mapVoiceNamesToFriendlyNames(allVoices);
            for (String voice : allVoices)
            {
                String friendly = voiceNamesMap.get(voice);
                if (friendly == null)
                {
                    continue;
                }
                displayNames.add(friendly);
                displayToVoiceId.put(friendly, voice);
                voiceIdToDisplay.put(voice, friendly);
            }
            if (!displayNames.isEmpty())
            {
                defaultDisplay = displayNames.get(0);
            }
        }

        binding.characterSettingsLayout.removeAllViews();
        for (int i = 0; i < storyCharacters.size(); i++)
        {
            String currentVoice = storyCharacters.get(i).getVoice();


            View itemView = getLayoutInflater().inflate(R.layout.character_settings_item, binding.characterSettingsLayout, false);
            final Spinner voicePicker = itemView.findViewById(R.id.characterSettingsVoice);
            TextView characterName = itemView.findViewById(R.id.characterSettingsName);
            TextView characterAvatar = itemView.findViewById(R.id.characterSettingsAvatar);
            TextView characterGender = itemView.findViewById(R.id.characterSettingsGender);
            Button playVoiceSampleButton = itemView.findViewById(R.id.playSampleVoiceBtn);

            // Attach all voices to the spinner
            ArrayAdapter<String> adapter = new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_item, displayNames);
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
                        // Store the resolved voice id for the current mode.
                        characterSettingsViewModel.updateCharacterVoice(selectedCharacter.getName(), displayToVoiceId.get(selectedVoice));
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> adapterView)
                {

                }
            });

            // Pre-select: use the stored voice only if it belongs to the current mode's
            // set; otherwise fall back to the mode's default.
            String friendlyCurrentVoice = voiceIdToDisplay.get(currentVoice);
            if (friendlyCurrentVoice == null && voiceMode == VoiceMode.LOCAL_NEURAL)
            {
                // Show the same stable per-character preset synthesis will use
                // (SceneAudioOrchestrator.resolveVoice), not one shared default.
                String name = storyCharacters.get(i).getName();
                friendlyCurrentVoice = voiceIdToDisplay.get(SupertonicVoices.defaultVoiceFor(
                        name, storyCharacters.get(i).getGender(), "Narrator".equals(name)));
            }
            if (friendlyCurrentVoice == null && voiceMode == VoiceMode.KITTEN)
            {
                String name = storyCharacters.get(i).getName();
                friendlyCurrentVoice = voiceIdToDisplay.get(KittenVoices.defaultVoiceFor(
                        name, storyCharacters.get(i).getGender(), "Narrator".equals(name)));
            }
            if (friendlyCurrentVoice == null && voiceMode == VoiceMode.BG_NEURAL)
            {
                String name = storyCharacters.get(i).getName();
                friendlyCurrentVoice = voiceIdToDisplay.get(BgTtsVoices.defaultVoiceFor(
                        name, storyCharacters.get(i).getGender(), "Narrator".equals(name)));
            }
            if (friendlyCurrentVoice == null && voiceMode == VoiceMode.SONIOX)
            {
                String name = storyCharacters.get(i).getName();
                friendlyCurrentVoice = voiceIdToDisplay.get(SonioxVoices.defaultVoiceFor(
                        name, storyCharacters.get(i).getGender(), "Narrator".equals(name)));
            }
            if (friendlyCurrentVoice == null && voiceMode == VoiceMode.ELEVENLABS)
            {
                String name = storyCharacters.get(i).getName();
                friendlyCurrentVoice = voiceIdToDisplay.get(ElevenLabsVoices.defaultVoiceFor(
                        name, storyCharacters.get(i).getGender(), "Narrator".equals(name)));
            }
            if (friendlyCurrentVoice == null)
            {
                friendlyCurrentVoice = defaultDisplay;
            }
            int currentVoiceId = adapter.getPosition(friendlyCurrentVoice);
            if (currentVoiceId < 0)
            {
                currentVoiceId = 0;
            }
            voicePicker.setSelection(currentVoiceId);
            int genderLabel = R.string.characters_voice_general;
            String gender = storyCharacters.get(i).getGender();
            if("male".equals(gender))
            {
                genderLabel = R.string.characters_voice_male;
            }
            else if("female".equals(gender))
            {
                genderLabel = R.string.characters_voice_female;
            }
            characterGender.setText(genderLabel);

            // Cast colour: the same name-keyed colour the character wears everywhere
            String castName = storyCharacters.get(i).getName();
            characterAvatar.setText(CastColor.initials(castName));
            characterAvatar.setTextColor(CastColor.onSolid(requireContext(), castName));
            characterAvatar.setBackgroundTintList(ColorStateList.valueOf(CastColor.solid(requireContext(), castName)));

            // Set up the text view
            characterName.setText(storyCharacters.get(i).getName());

            // First-person books: the Narrator's voice is each scene's POV character's
            // voice (dynamic redirect at synthesis time) — lock its picker so a manual
            // choice can't silently apply to third-person scenes only.
            if (narratorPovLocked && "Narrator".equals(storyCharacters.get(i).getName()))
            {
                voicePicker.setEnabled(false);
                characterName.setText(getString(R.string.narrator_follows_pov_label));
            }

            playVoiceSampleButton.setOnClickListener(new View.OnClickListener()
            {
                @Override
                public void onClick(View view)
                {
                    // Preview the row's CURRENTLY selected voice in the active mode.
                    Object selected = voicePicker.getSelectedItem();
                    if (selected == null)
                    {
                        return;
                    }
                    String voiceId = displayToVoiceId.get((String) selected);
                    if (voiceId != null)
                    {
                        characterSettingsViewModel.previewVoice(voiceId);
                    }
                }
            });

            // Add the view to the linear layout
            binding.characterSettingsLayout.addView(itemView);
        }
    }

    /** Capitalizes the first letter of an OpenAI voice id, e.g. {@code "alloy" -> "Alloy"}. */
    private String capitalize(String value)
    {
        if (value == null || value.isEmpty())
        {
            return value;
        }
        return value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1);
    }
    
    @Override
    public void onDestroyView()
    {
        // Do NOT destroy TTS here: this ViewModel is scoped to the nav graph and
        // survives rotation, so tearing the shared TTS engine down on every view
        // teardown causes churn/races. Teardown happens in the ViewModel's
        // onCleared() instead.
        super.onDestroyView();
        // Release the sample player tied to this view's lifecycle.
        if (samplePlayer != null)
        {
            samplePlayer.release();
            samplePlayer = null;
        }
        binding = null;
    }
}