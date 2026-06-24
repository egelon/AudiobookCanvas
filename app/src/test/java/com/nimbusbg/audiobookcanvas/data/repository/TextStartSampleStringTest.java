package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.FileSampleListener;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TextStartSampleStringTest {

    @Test
    public void getTextStartSample_fromString_returnsLeadingChars() throws Exception {
        TextFileRepository repo = new TextFileRepository(ApplicationProvider.getApplicationContext());
        repo.setMaxChunkSize(10);
        final AtomicReference<String> sample = new AtomicReference<>();
        final CountDownLatch latch = new CountDownLatch(1);
        repo.getTextStartSample("0123456789ABCDEF", new FileSampleListener() {
            @Override public void OnSampleLoaded(String s) { sample.set(s); latch.countDown(); }
        });
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertEquals("0123456789", sample.get());
    }
}
