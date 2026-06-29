package com.nimbusbg.audiobookcanvas.data.singletons;

import android.content.Context;

import java.io.File;
import java.util.concurrent.TimeUnit;

import okhttp3.Cache;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

public class OkHttpSingleton
{
    private static OkHttpSingleton instance;
    private static Context ctx;
    
    private static OkHttpClient gptApiClient;
    private static String gptApiCacheName;
    private static int gptApiCacheSizeMb;
    private static int numThreads;

    private OkHttpSingleton(Context context)
    {
        ctx = context;
        
        gptApiCacheName = "okhttp";
        gptApiCacheSizeMb = 1;
        numThreads = Runtime.getRuntime().availableProcessors();
        gptApiClient = getGptApiClient();
    }
    
    public static synchronized OkHttpSingleton getInstance(Context context)
    {
        if (instance == null)
        {
            instance = new OkHttpSingleton(context);
        }
        return instance;
    }
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    public OkHttpClient getGptApiClient()
    {
        if(gptApiClient == null)
        {
            Dispatcher requestDispatcher = new Dispatcher();
            requestDispatcher.setMaxRequestsPerHost(numThreads);
            
            gptApiClient = new OkHttpClient().newBuilder()
                    // gpt-5.4 is a reasoning model and the NER call now also emits the
                    // per-chunk scenes array, so a single completion can legitimately run
                    // well past a minute. 60s read timeout was tripping mid-response
                    // ("NER error: timeout"); give reasoning + structured output real headroom.
                    .readTimeout(180, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    // 2s connect timeout spuriously fails on slow/handoff mobile networks.
                    .connectTimeout(15,TimeUnit.SECONDS)
                    .connectionPool(new ConnectionPool(numThreads,5,TimeUnit.SECONDS))
                    .cache(new Cache(new File(ctx.getCacheDir(), gptApiCacheName), gptApiCacheSizeMb * 1024 * 1024))
                    .dispatcher(requestDispatcher)
                    .build();
        }
        return gptApiClient;
    }

    public Request createRequest(String url, String requestBody, String apiKey)
    {
        return new Request.Builder()
                .url(url)
                .post(RequestBody.create(requestBody, MediaType.parse("application/json; charset=utf-8")))
                .addHeader("Content-Type", "application/json")
                .addHeader("Authorization", "Bearer " + apiKey)
                .build();
    }
    
    public void cancelAllRequests()
    {
        getGptApiClient().dispatcher().cancelAll();
    }
}
