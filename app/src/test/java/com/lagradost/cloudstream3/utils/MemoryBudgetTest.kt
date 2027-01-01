package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryBudgetTest {
    private val mb = 1024L * 1024L

    @Test
    fun lowRamDeviceGetsTightBudgets() {
        val spec = MemoryBudget.compute(memoryClassMb = 128, isLowRam = true)
        assertTrue(spec.coilMemoryBytes in (12L * mb)..(24L * mb))
        assertTrue(spec.siteThumbnailsBytes <= 4 * mb)
        assertTrue(spec.homeThumbBytes <= 4 * mb)
        assertTrue(spec.shortsFrameBytes <= 4 * mb)
        assertTrue(spec.libraryThumbMaxEntries <= 48)
    }

    @Test
    fun standardDeviceStaysWellBelowLegacyBloat() {
        val spec = MemoryBudget.compute(memoryClassMb = 256, isLowRam = false)
        assertTrue(spec.coilMemoryBytes <= 48L * mb)
        assertTrue(spec.totalCustomBytes <= 28L * mb)
        assertTrue(spec.coilMemoryBytes + spec.totalCustomBytes < 80L * mb)
    }

    @Test
    fun highEndDeviceCapsCoilAndCustomCaches() {
        val spec = MemoryBudget.compute(memoryClassMb = 512, isLowRam = false)
        assertTrue(spec.coilMemoryBytes <= 64L * mb)
        assertTrue(spec.siteThumbnailsBytes <= 12 * mb)
        assertTrue(spec.homeThumbBytes <= 8 * mb)
        assertTrue(spec.shortsFrameBytes <= 8 * mb)
        assertTrue(spec.libraryPreloadBytes <= 8L * mb)
    }
}
