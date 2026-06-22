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
    
    private static OkHttpClient elevenLabsApiClient;
    private static String elevenLabsApiCacheName;
    private static int elevenLabsApiCacheSizeMb;
    private static int elevenLabsMaxRequests;
    
    private OkHttpSingleton(Context context)
    {
        ctx = context;
        
        gptApiCacheName = "okhttp";
        gptApiCacheSizeMb = 1;
        numThreads = Runtime.getRuntime().availableProcessors();
        gptApiClient = getGptApiClient();
    
        elevenLabsApiCacheName = "elevenLabs";
        elevenLabsApiCacheSizeMb = 1;
        elevenLabsMaxRequests = 2;
        elevenLabsApiClient = getElevenLabsApiClientApiClient();
    }
    
    public static synchronized OkHttpSingleton getInstance(Context context)
    {
        if (instance == null)
        {
            instance = new OkHttpSingleton(context);
        }
        return instance;
    }
    
    
    
    
    
    public OkHttpClient getElevenLabsApiClientApiClient()
    {
        if(elevenLabsApiClient == null)
        {
            Dispatcher requestDispatcher = new Dispatcher();
            requestDispatcher.setMaxRequestsPerHost(elevenLabsMaxRequests);
    
            elevenLabsApiClient = new OkHttpClient().newBuilder()
                    .readTimeout(10, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .connectTimeout(2,TimeUnit.SECONDS)
                    .connectionPool(new ConnectionPool(elevenLabsMaxRequests,5,TimeUnit.SECONDS))
                    .cache(new Cache(new File(ctx.getCacheDir(), elevenLabsApiCacheName), elevenLabsApiCacheSizeMb * 1024 * 1024))
                    .dispatcher(requestDispatcher)
                    .build();
        }
        return elevenLabsApiClient;
    }
    
    
    
    
    
    
    
    
    
    
    
    public OkHttpClient getGptApiClient()
    {
        if(gptApiClient == null)
        {
            Dispatcher requestDispatcher = new Dispatcher();
            requestDispatcher.setMaxRequestsPerHost(numThreads);
            
            gptApiClient = new OkHttpClient().newBuilder()
                    .readTimeout(60, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .connectTimeout(2,TimeUnit.SECONDS)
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
    
    public Request createElevenlabsRequest(String endpoint, String voice_id, String output_format, String requestBody, String apiKey)
    {
        String url = endpoint + "/" + voice_id + "?output_format=" + output_format;
        return new Request.Builder()
                .url(url)
                .post(RequestBody.create(requestBody, MediaType.parse("application/json; charset=utf-8")))
                .addHeader("Content-Type", "application/json")
                .addHeader("xi-api-key", apiKey)
                .build();
    }
    
    public void cancelAllRequests()
    {
        getGptApiClient().dispatcher().cancelAll();
    }
}
