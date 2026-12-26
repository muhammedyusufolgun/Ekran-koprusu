package com.olgun.ekrankoprusu

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureSizingTest {
    @Test fun fullHdOnTallPhoneAndRotation() {
        assertEquals(1080 to 2640, CaptureSizing.size(1080, 2640))
        assertEquals(2640 to 1080, CaptureSizing.size(2640, 1080))
    }
    @Test fun higherResolutionScalesWithoutDistortion() {
        assertEquals(1080 to 2400, CaptureSizing.size(1440, 3200))
        assertEquals(1920 to 1080, CaptureSizing.size(2560, 1440))
    }
    @Test fun lowResolutionIsNotUpscaled() {
        assertEquals(720 to 1600, CaptureSizing.size(720, 1600))
    }
    @Test fun extremeAspectRatioIsBounded() {
        assertEquals(800 to 3200, CaptureSizing.size(1000, 4000))
    }
}
