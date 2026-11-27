package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.nimbusbg.soundgen.Sa3Engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class SoundGenModelRepositoryTest
{
    private static final String HF_COMMIT = "30cb2644da54bfa63275d1bc7f1fa67fc718680f";
    private static final String GITHUB_COMMIT = "06e64184c8a07214453aae489d6d7cb464a8eca1";

    /** The pinned table, as literals: path, bytes, sha256, the commit its URL must carry. */
    private static final String[][] PINNED = {
            {"tokenizer.model", "4241003",
                    "61a7b147390c64585d6c3543dd6fc636906c9af3865a5548f27f31aee1d4c8e2", GITHUB_COMMIT},
            {"t5gemma/encoder_fp16.tflite", "563818608",
                    "8530d0b3e6b9b9dcf1239145c2a853fb749708eaddbb472ff8f0802b50059372", HF_COMMIT},
            {"sa3-sm-sfx/dit_w8a8.tflite", "539350360",
                    "d3f99409f446eff9a625768ba2ee09a2347ea90c4897c1662fbcd8837fae3045", HF_COMMIT},
            {"same-s/dec_w8a8.tflite", "94092016",
                    "2fc31cdc42a54342233fb8c6da636565b1191d97002665e21812e981490434a6", HF_COMMIT},
    };

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void filesPinned()
    {
        assertEquals(4, SoundGenModelRepository.FILES.length);
        for (String[] pin : PINNED)
        {
            SoundGenModelRepository.ModelFile f = find(pin[0]);
            assertEquals(pin[0], Long.parseLong(pin[1]), f.bytes);
            assertEquals(pin[0], pin[2], f.sha256);
            assertTrue(pin[0], f.sha256.matches("[0-9a-f]{64}"));
            assertTrue(f.url, f.url.startsWith("https://"));
            assertTrue(f.url, f.url.contains("/" + pin[3] + "/"));
            assertTrue(f.url, f.url.endsWith("/" + pin[0]));
        }
    }

    @Test
    public void totalBytesSum()
    {
        long sum = 0;
        for (SoundGenModelRepository.ModelFile f : SoundGenModelRepository.FILES)
        {
            sum += f.bytes;
        }
        assertEquals(1_201_501_987L, sum);
    }

    @Test
    public void namesAndFreeSpaceFloor()
    {
        assertEquals("sa3-sm-sfx-v1", SoundGenModelRepository.MODEL_DIR_NAME);
        assertEquals(3_145_728_000L, SoundGenModelRepository.REQUIRED_FREE_BYTES);
    }

    /** The installer lays the files out exactly where the engine looks for them. */
    @Test
    public void pathsAreTheEnginesModelFiles()
    {
        List<String> paths = new ArrayList<>();
        for (SoundGenModelRepository.ModelFile f : SoundGenModelRepository.FILES)
        {
            paths.add(f.path);
        }
        assertArrayEquals(Sa3Engine.FILES, paths.toArray(new String[0]));
    }

    @Test
    public void completeNeedsEveryFileAtItsExactSize() throws IOException
    {
        SoundGenModelRepository.ModelFile[] files = {
                new SoundGenModelRepository.ModelFile("http://localhost/a", "a.bin", 3, ""),
                new SoundGenModelRepository.ModelFile("http://localhost/b", "sub/b.bin", 5, ""),
        };
        File dir = tmp.newFolder("model");
        assertFalse(SoundGenModelRepository.isComplete(null, files));
        assertFalse(SoundGenModelRepository.isComplete(new File(dir, "absent"), files));
        assertFalse(SoundGenModelRepository.isComplete(dir, files));
        Files.write(new File(dir, "a.bin").toPath(), new byte[3]);
        assertFalse(SoundGenModelRepository.isComplete(dir, files));   // sub/b.bin missing
        File sub = new File(dir, "sub");
        assertTrue(sub.mkdir());
        Files.write(new File(sub, "b.bin").toPath(), new byte[4]);
        assertFalse(SoundGenModelRepository.isComplete(dir, files));   // one byte short
        Files.write(new File(sub, "b.bin").toPath(), new byte[5]);
        assertTrue(SoundGenModelRepository.isComplete(dir, files));
        // The weight cache the engine writes next to a model does not change the verdict.
        Files.write(new File(sub, "b.bin.xnnwc").toPath(), new byte[9]);
        assertTrue(SoundGenModelRepository.isComplete(dir, files));
    }

    @Test
    public void aDirectoryWithoutThePinnedFilesIsNotInstalled() throws IOException
    {
        File dir = tmp.newFolder("wrong");
        for (String path : Sa3Engine.FILES)
        {
            File f = new File(dir, path);
            assertTrue(f.getParentFile().isDirectory() || f.getParentFile().mkdirs());
            Files.write(f.toPath(), new byte[]{1});   // present, but not the pinned size
        }
        assertFalse(SoundGenModelRepository.isComplete(dir));
        assertFalse(SoundGenModelRepository.isComplete(null));
    }

    @Test
    public void fetchedFileIsVerifiedAndMovedIntoItsSubdirectory() throws Exception
    {
        byte[] body = "model bytes".getBytes(StandardCharsets.UTF_8);
        SoundGenModelRepository.ModelFile f = new SoundGenModelRepository.ModelFile(
                "http://localhost/sub/m.bin", "sub/m.bin", body.length, sha256(body));
        File dir = tmp.newFolder("install");
        List<Long> progress = new ArrayList<>();

        SoundGenModelRepository.fetchInto(serving(body), dir, f, progress::add);

        assertArrayEquals(body, Files.readAllBytes(new File(dir, "sub/m.bin").toPath()));
        assertFalse(new File(dir, "sub/m.bin.part").exists());
        assertEquals(Long.valueOf(body.length), progress.get(progress.size() - 1));
    }

    @Test
    public void checksumMismatchLeavesNothingInPlace() throws Exception
    {
        byte[] body = "tampered".getBytes(StandardCharsets.UTF_8);
        SoundGenModelRepository.ModelFile f = new SoundGenModelRepository.ModelFile(
                "http://localhost/sub/m.bin", "sub/m.bin", body.length,
                sha256("expected".getBytes(StandardCharsets.UTF_8)));
        File dir = tmp.newFolder("bad");
        try
        {
            SoundGenModelRepository.fetchInto(serving(body), dir, f, null);
            fail("expected a fatal checksum failure");
        }
        catch (ResumableDownload.FatalDownloadException expected)
        {
            // fatal, so the retry loop does not download the same bytes again
        }
        assertFalse(new File(dir, "sub/m.bin").exists());
        assertFalse(new File(dir, "sub/m.bin.part").exists());
    }

    @Test
    public void deleteRemovesModelsPartialsAndWeightCaches() throws IOException
    {
        File dir = tmp.newFolder("installed");
        File sub = new File(dir, "t5gemma");
        assertTrue(sub.mkdir());
        Files.write(new File(dir, "tokenizer.model").toPath(), new byte[]{1});
        Files.write(new File(sub, "encoder_fp16.tflite").toPath(), new byte[]{1});
        Files.write(new File(sub, "encoder_fp16.tflite.xnnwc").toPath(), new byte[]{1});
        Files.write(new File(sub, "encoder_fp16.tflite.part").toPath(), new byte[]{1});

        SoundGenModelRepository.deleteRecursively(dir);

        assertFalse(dir.exists());
    }

    private static SoundGenModelRepository.ModelFile find(String path)
    {
        for (SoundGenModelRepository.ModelFile f : SoundGenModelRepository.FILES)
        {
            if (f.path.equals(path))
            {
                return f;
            }
        }
        throw new AssertionError("no pinned entry for " + path);
    }

    private static OkHttpClient serving(byte[] body)
    {
        return new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create(body, MediaType.get("application/octet-stream")))
                .build()).build();
    }

    private static String sha256(byte[] bytes) throws Exception
    {
        return ResumableDownload.toHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
