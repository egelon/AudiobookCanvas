package com.nimbusbg.audiobookcanvas.data.repository;

import android.util.Log;

import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Generic resumable HTTP download + SHA-256 verify shared by the on-device model repositories
 * ({@link SupertonicModelRepository}, {@link KittenModelRepository},
 * {@link SoundGenModelRepository}). Stateless: callers own
 * their LiveData, retry loop and partial-file location.
 */
final class ResumableDownload
{
    private static final String TAG = "ResumableDownload";

    private ResumableDownload()
    {
    }

    /** The plain client model downloads use (never the OpenAI client; it would attach the API key). */
    static OkHttpClient newClient()
    {
        return new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
    }

    /**
     * {@link #fetch} from {@code url}; when the server answers that it no longer has it (404/410),
     * from {@code fallbackUrl}. For a pinned revision whose upstream may rewrite its history: the
     * caller's checksum, not the address, is what vouches for the bytes.
     */
    static void fetchWithFallback(OkHttpClient client, String url, String fallbackUrl, File partial,
                                  long expectedBytes, @Nullable LongConsumer progress) throws IOException
    {
        try
        {
            fetch(client, url, partial, expectedBytes, progress);
        }
        catch (FatalDownloadException e)
        {
            if (!e.gone)
            {
                throw e;
            }
            Log.w(TAG, "the pinned address is gone; trying the current one");
            fetch(client, fallbackUrl, partial, expectedBytes, progress);
        }
    }

    static void fetch(OkHttpClient client, String url, File partial, long expectedBytes) throws IOException
    {
        fetch(client, url, partial, expectedBytes, null);
    }

    /**
     * Brings {@code partial} up to the full download, continuing from its current length
     * with a {@code Range} request. Bytes are flushed to disk as they arrive, so whatever was
     * received before a failure is kept for the next attempt. {@code progress} (nullable)
     * receives the running byte count of this file.
     */
    static void fetch(OkHttpClient client, String url, File partial, long expectedBytes,
                      @Nullable LongConsumer progress) throws IOException
    {
        long have = partial.length();
        if (have >= expectedBytes)
        {
            return;   // complete from an earlier attempt; the checksum decides
        }
        Request.Builder request = new Request.Builder().url(url);
        if (have > 0)
        {
            request.header("Range", "bytes=" + have + "-");
        }
        try (Response response = client.newCall(request.build()).execute())
        {
            ResponseBody body = response.body();
            int code = response.code();
            if (code == 416)
            {
                // Our partial file doesn't fit the server's object: start over next attempt.
                //noinspection ResultOfMethodCallIgnored
                partial.delete();
                throw new IOException("server rejected the resume range; restarting");
            }
            if (!response.isSuccessful() || body == null)
            {
                String message = "download failed: HTTP " + code;
                if (code >= 400 && code < 500 && code != 408 && code != 429)
                {
                    throw new FatalDownloadException(message, code == 404 || code == 410);
                }
                throw new IOException(message);
            }
            long offset = bodyOffset(code, have, response.header("Content-Range"));
            if (offset < 0)
            {
                //noinspection ResultOfMethodCallIgnored
                partial.delete();
                throw new IOException("unexpected Content-Range " + response.header("Content-Range"));
            }
            if (offset == 0 && have > 0)
            {
                Log.i(TAG, "server ignored the resume range; downloading from the start");
            }
            else if (offset > 0)
            {
                Log.i(TAG, "resuming download at byte " + offset);
            }
            try (InputStream in = body.byteStream();
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(partial, offset > 0)))
            {
                byte[] buf = new byte[64 * 1024];
                long done = offset;
                int n;
                while ((n = in.read(buf)) > 0)
                {
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null)
                    {
                        progress.accept(done);
                    }
                }
                if (done < expectedBytes)
                {
                    // Truncated reply with no I/O error: keep the partial file and let the caller resume.
                    throw new IOException("download ended early at byte " + done + " of " + expectedBytes);
                }
            }
        }
    }

    /** A mismatch discards the file (a resumed file can't be repaired) and is fatal for this tap. */
    static void verifySha256(File f, String expectedHex) throws IOException
    {
        MessageDigest sha;
        try
        {
            sha = MessageDigest.getInstance("SHA-256");
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IOException(e);
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(f)))
        {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0)
            {
                sha.update(buf, 0, n);
            }
        }
        if (!expectedHex.equals(toHex(sha.digest())))
        {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            throw new FatalDownloadException("download is corrupt (checksum mismatch); tap to download again");
        }
    }

    /** Not worth auto-retrying (bad checksum, missing file on the server, no storage). */
    static final class FatalDownloadException extends IOException
    {
        /** The server answered that the file does not exist at that address (HTTP 404/410). */
        final boolean gone;

        FatalDownloadException(String message)
        {
            this(message, false);
        }

        FatalDownloadException(String message, boolean gone)
        {
            super(message);
            this.gone = gone;
        }
    }

    /**
     * Where a successful response's body starts in the file: 0 for a full 200 (server ignored
     * the Range, so overwrite), {@code requestedFrom} for a 206 whose {@code Content-Range}
     * starts exactly there, or -1 when the response can't be appended safely.
     */
    static long bodyOffset(int code, long requestedFrom, @Nullable String contentRange)
    {
        if (code == 200)
        {
            return 0;
        }
        if (code != 206 || contentRange == null)
        {
            return -1;
        }
        // "bytes <start>-<end>/<total|*>"
        String v = contentRange.trim();
        if (!v.startsWith("bytes "))
        {
            return -1;
        }
        int dash = v.indexOf('-');
        if (dash < 0)
        {
            return -1;
        }
        try
        {
            long start = Long.parseLong(v.substring("bytes ".length(), dash).trim());
            return start == requestedFrom ? start : -1;
        }
        catch (NumberFormatException e)
        {
            return -1;
        }
    }

    static String toHex(byte[] bytes)
    {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes)
        {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
