package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TxtFileRepositoryTest {

    @Test
    public void extractFromStream_decodesUtf8() throws Exception {
        TxtFileRepository repo = new TxtFileRepository(ApplicationProvider.getApplicationContext());
        String content = "Hello — съ дъ\nsecond line";
        String out = repo.extractFromStream(
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        assertEquals(content, out);
    }
}
