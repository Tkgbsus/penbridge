package com.penbridge.tablet.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpProgressTest {
    @Test
    fun blockedFromStart() {
        val progress = UdpProgress()
        assertFalse(progress.isStalled(sent = 29, received = 0))
        assertTrue(progress.isStalled(sent = 30, received = 0))
    }

    @Test
    fun blockedAfterSuccessfulDelivery() {
        val progress = UdpProgress()
        assertFalse(progress.isStalled(sent = 30, received = 30))
        assertFalse(progress.isStalled(sent = 59, received = 30))
        assertTrue(progress.isStalled(sent = 60, received = 30))
    }

    @Test
    fun partialLossAndIdleTimeDoNotAccumulate() {
        val progress = UdpProgress()
        for (i in 1L..100L) {
            assertFalse(progress.isStalled(sent = i * 10, received = i * 9))
        }
        repeat(50) { assertFalse(progress.isStalled(sent = 1000, received = 900)) }
    }
}
