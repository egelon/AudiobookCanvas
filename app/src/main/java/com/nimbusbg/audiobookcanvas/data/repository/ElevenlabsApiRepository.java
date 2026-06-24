package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.network.ElevenlabsTextToSpeechRequestBody;
import com.nimbusbg.audiobookcanvas.data.network.ElevenlabsVoicesSettings;
import com.nimbusbg.audiobookcanvas.data.singletons.OkHttpSingleton;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;

public class ElevenlabsApiRepository
{
    private String elevenlabsTTSEndpoint;
    private String API_key;
    private char dialogueStartChar, dialogueEndChar;
    
    Context appContext;
    
    public ElevenlabsApiRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(appContext);
        this.API_key = "sk_71a63472a9004718ac83c69f73a59b1e3654e1bd53401b0f";
        this.elevenlabsTTSEndpoint = "https://api.elevenlabs.io/v1/text-to-speech";
    }
    
    public void setDialogueStartChar(char dialogueStartChar) { this.dialogueStartChar = dialogueStartChar; }
    public void setDialogueEndChar(char dialogueEndChar) { this.dialogueEndChar = dialogueEndChar; }
    
    private String voiceNameToVoiceId(String voiceName)
    {
        switch(voiceName)
        {
            case "Sarah" : {return "EXAVITQu4vr4xnSDxMaL";} //young female
            case "Laura" : {return "FGY2WhTYpPnrIDTdsKH5";} //young female
            case "Charlie" : {return "IKne3meq5aSn9XLyUdCD";} //middle aged male
            case "George" : {return "JBFqnCBsd6RMkjVDRZzb";} //middle aged male
            case "Callum" : {return "N2lVS1w4EtoT3dr4eOWO";} //middle aged male
            case "Liam" : {return "TX3LPaxmHKxFdv7VOQHJ";} //young male
            case "Charlotte" : {return "XB0fDUnXU5powFXDhCwa";} //young female
            case "Alice" : {return "Xb7hH8MSUJpSbSDYk0k2";} //middle aged female
            case "Matilda" : {return "XrExE9yKIg1WjnnlVkGX";} //middle aged female
            case "Will" : {return "bIHbv24MWmeRgasZH58o";} //young male
            case "Jessica" : {return "cgSgspJ2msm6clMCkdW9";} //young female
            case "Eric" : {return "cjVigY5qzO86Huf0OWal";} //middle aged male
            case "Chris" : {return "iP95p4xoKVk53GoZ742B";} //middle aged male
            case "Brian" : {return "nPczCjzI2devNBz1zQrb";} //middle aged male
            case "Daniel" : {return "onwK4e9ZLuTAKqWW03F9";} //middle aged male
            case "Lily" : {return "pFZP5JQG7iQjIQuC4Bku";} //middle aged female
            case "Bill" : {return "pqHfZKP75CvOlQylNhV4";} //old male
            default: {return "EXAVITQu4vr4xnSDxMaL";} //Sarah
        }
    }
    
    public void getSpeech(String textToSpeak, String voice_name, String filename, String output_format, ApiResponseListener responseListener)
    {
        ElevenlabsVoicesSettings voiceSettings = new ElevenlabsVoicesSettings(0.5f, 0.5f);
        voiceSettings.setUse_speaker_bost(false);
        
        ElevenlabsTextToSpeechRequestBody requestBody = new ElevenlabsTextToSpeechRequestBody(textToSpeak, voiceSettings);
        
        Gson gson = new Gson();
        String requestBodyJSON = gson.toJson(requestBody);
        String voice_id = voiceNameToVoiceId(voice_name);
        enqueueRequest(elevenlabsTTSEndpoint, voice_id, output_format, requestBodyJSON, responseListener);
    }
    
    private void enqueueRequest(String endpoint, String voice_id, String output_format, String jsonRequestBody, ApiResponseListener responseListener)
    {
        Request request = OkHttpSingleton.getInstance(appContext).createElevenlabsRequest(endpoint, voice_id, output_format, jsonRequestBody, API_key);
        OkHttpSingleton.getInstance(appContext).getGptApiClient().newCall(request).enqueue(new Callback()
        {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e)
            {
                responseListener.OnError(call, e);
            }
            
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                responseListener.OnResponse(call, response);
            }
        });
    }
    
    
}
