package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Tests for the shared resumable-download helpers (Robolectric only for {@code Log}). */
@RunWith(RobolectricTestRunner.class)
public class ResumableDownloadTest
{
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void truncatedBodyKeepsPartialAndThrowsRetryable() throws IOException
    {
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create(new byte[10], MediaType.get("application/octet-stream")))
                .build()).build();
        File partial = new File(tmp.getRoot(), "x.part");
        try
        {
            ResumableDownload.fetch(client, "http://localhost/x", partial, 100);
            fail("expected IOException");
        }
        catch (ResumableDownload.FatalDownloadException e)
        {
            fail("must be retryable, not fatal");
        }
        catch (IOException expected)
        {
            // expected
        }
        assertTrue(partial.isFile());
        assertEquals(10, partial.length());
    }

    /** Answers {@code pinnedCode} at /pinned and the whole 10-byte file anywhere else; records the paths asked. */
    private static OkHttpClient pinnedAnswers(int pinnedCode, List<String> asked)
    {
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            asked.add(path);
            int code = path.equals("/pinned") ? pinnedCode : 200;
            return new Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                    .body(ResponseBody.create(new byte[code == 200 ? 10 : 3], MediaType.get("application/octet-stream")))
                    .build();
        }).build();
    }

    private File fetchPinned(int pinnedCode, List<String> asked) throws IOException
    {
        File partial = new File(tmp.getRoot(), "y.part");
        ResumableDownload.fetchWithFallback(pinnedAnswers(pinnedCode, asked), "http://localhost/pinned",
                "http://localhost/current", partial, 10, null);
        return partial;
    }

    @Test
    public void aVanishedPinIsFetchedFromTheCurrentRevision() throws IOException
    {
        for (int gone : new int[]{404, 410})
        {
            List<String> asked = new ArrayList<>();
            File partial = fetchPinned(gone, asked);
            assertEquals(Arrays.asList("/pinned", "/current"), asked);
            assertEquals(10, partial.length());
            assertTrue(partial.delete());
        }
    }

    @Test
    public void theFallbackIsAskedOnlyWhenThePinIsGone() throws IOException
    {
        List<String> asked = new ArrayList<>();
        assertTrue(fetchPinned(200, asked).delete());
        assertEquals(Collections.singletonList("/pinned"), asked);
        for (int code : new int[]{403, 429, 500})
        {
            asked.clear();
            try
            {
                fetchPinned(code, asked);
                fail("expected IOException for HTTP " + code);
            }
            catch (IOException expected)
            {
                assertTrue(expected.getMessage().contains("HTTP " + code));
            }
            assertEquals(Collections.singletonList("/pinned"), asked);
        }
    }

    @Test
    public void hexIsLowercaseAndZeroPadded()
    {
        assertEquals("00ff0a", ResumableDownload.toHex(new byte[]{0, (byte) 0xff, 0x0a}));
    }

    @Test
    public void resumeAppendsOnlyWhenTheRangeStartsWhereWeAsked()
    {
        assertEquals(5000, ResumableDownload.bodyOffset(206, 5000, "bytes 5000-128774317/128774318"));
        assertEquals(5000, ResumableDownload.bodyOffset(206, 5000, "bytes 5000-128774317/*"));
        assertEquals(-1, ResumableDownload.bodyOffset(206, 5000, "bytes 0-128774317/128774318"));
        assertEquals(-1, ResumableDownload.bodyOffset(206, 5000, null));
        assertEquals(-1, ResumableDownload.bodyOffset(206, 5000, "garbage"));
        assertEquals(-1, ResumableDownload.bodyOffset(206, 5000, "bytes x-y/z"));
    }

    @Test
    public void fullResponseRestartsFromZero()
    {
        // Server ignored the Range header: overwrite the partial file.
        assertEquals(0, ResumableDownload.bodyOffset(200, 5000, null));
        assertEquals(0, ResumableDownload.bodyOffset(200, 0, null));
        assertEquals(-1, ResumableDownload.bodyOffset(204, 5000, null));
    }
}
