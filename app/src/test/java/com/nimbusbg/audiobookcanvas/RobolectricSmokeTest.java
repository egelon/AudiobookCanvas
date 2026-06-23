package com.nimbusbg.audiobookcanvas;

import static org.junit.Assert.assertNotNull;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RobolectricSmokeTest {
    @Test
    public void applicationContextIsAvailable() {
        assertNotNull(ApplicationProvider.getApplicationContext());
    }
}
