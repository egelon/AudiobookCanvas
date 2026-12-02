package com.nimbusbg.audiobookcanvas.data.singletons;

import android.content.Context;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.BuildConfig;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Cache;
import okhttp3.CacheControl;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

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
            
            OkHttpClient.Builder builder = new OkHttpClient().newBuilder();
            // Verbose request/response body logging for debugging the OpenAI calls
            // (debug builds only). peekBody() copies the body so the real response is
            // left intact for the caller; headers are NOT logged (avoids leaking the key).
            if (BuildConfig.DEBUG)
            {
                builder.addInterceptor(new BodyLoggingInterceptor());
            }
            gptApiClient = builder
                    // gpt-6.2-sol is a reasoning model and the unified per-chunk NER call now also
                    // emits the per-chunk scenes array, so a single completion can legitimately
                    // run well past a minute. OkHttp's 10s default read timeout (and the earlier
                    // 60s) tripped mid-response ("NER error: timeout"); give reasoning +
                    // structured output real headroom on both the read and the whole call.
                    .readTimeout(180, TimeUnit.SECONDS)
                    .callTimeout(180, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    // 2s connect timeout spuriously fails on slow/handoff mobile networks.
                    .connectTimeout(30, TimeUnit.SECONDS)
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
    
    /**
     * Authenticated GET with no body. Forced to the network: the client carries an HTTP
     * {@link Cache}, and a cached 200 must never vouch for a key (e.g. the API key check).
     */
    public Request createGetRequest(String url, String apiKey)
    {
        return new Request.Builder()
                .url(url)
                .get()
                .cacheControl(CacheControl.FORCE_NETWORK)
                .addHeader("Authorization", "Bearer " + apiKey)
                .build();
    }

    public void cancelAllRequests()
    {
        getGptApiClient().dispatcher().cancelAll();
    }

    /**
     * Logs each OpenAI call's request body, response status/timing, and full response body.
     * Uses {@code peekBody} so the real response stream is left intact for the caller.
     * Long bodies are split into &lt;=3500-char chunks so logcat (~4 KB/line) does not
     * truncate the JSON. Headers (incl. the Authorization key) are intentionally NOT logged.
     */
    private static final class BodyLoggingInterceptor implements Interceptor
    {
        private static final String TAG = "OpenAiHttp";
        private static final int CHUNK = 3500;
        private static final long MAX_BODY_BYTES = 4L * 1024 * 1024; // 4MB peek cap

        @Override
        public Response intercept(Chain chain) throws IOException
        {
            Request request = chain.request();
            Log.d(TAG, "--> " + request.method() + " " + request.url());
            logBody("REQ", requestBodyToString(request));

            long start = System.nanoTime();
            Response response;
            try
            {
                response = chain.proceed(request);
            }
            catch (IOException e)
            {
                Log.d(TAG, "<-- FAILED " + request.url() + " : " + e);
                throw e;
            }
            long ms = (System.nanoTime() - start) / 1_000_000L;

            Log.d(TAG, "<-- " + response.code() + " " + response.message()
                    + " (" + ms + "ms) " + request.url());
            try
            {
                ResponseBody peek = response.peekBody(MAX_BODY_BYTES);
                logBody("RESP", peek.string());
            }
            catch (Exception e)
            {
                Log.d(TAG, "RESP body peek failed: " + e.getMessage());
            }
            return response;
        }

        private static String requestBodyToString(Request request)
        {
            RequestBody body = request.body();
            if (body == null)
            {
                return "(no body)";
            }
            try
            {
                Buffer buffer = new Buffer();
                body.writeTo(buffer);
                return buffer.readUtf8();
            }
            catch (Exception e)
            {
                return "(unreadable body: " + e.getMessage() + ")";
            }
        }

        private static void logBody(String prefix, String s)
        {
            if (s == null || s.isEmpty())
            {
                Log.d(TAG, prefix + ": (empty)");
                return;
            }
            int parts = (s.length() + CHUNK - 1) / CHUNK;
            for (int p = 0; p < parts; p++)
            {
                int from = p * CHUNK;
                int to = Math.min(s.length(), from + CHUNK);
                String tag = parts > 1 ? (prefix + "[" + (p + 1) + "/" + parts + "]") : prefix;
                Log.d(TAG, tag + ": " + s.substring(from, to));
            }
        }
    }
}
