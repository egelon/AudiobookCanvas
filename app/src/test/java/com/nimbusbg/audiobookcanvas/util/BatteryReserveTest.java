package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BatteryReserveTest
{
    @Test
    public void belowTheReserveAndNotChargingBlocks()
    {
        assertTrue(BatteryReserve.blocks(20, 18, false));
        assertFalse(BatteryReserve.blocks(20, 18, true));    // charging: carry on
        assertFalse(BatteryReserve.blocks(20, 20, false));   // at the reserve: carry on
        assertFalse(BatteryReserve.blocks(20, 85, false));
    }

    @Test
    public void offOrUnknownNeverBlocks()
    {
        assertFalse(BatteryReserve.blocks(0, 5, false));     // reserve 0 = off
        assertFalse(BatteryReserve.blocks(20, -1, false));   // level unknown
    }
}
