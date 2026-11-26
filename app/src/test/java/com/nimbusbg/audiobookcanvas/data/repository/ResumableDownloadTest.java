package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Pure-JVM tests for the shared resumable-download helpers. */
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
