package com.penbridge.tablet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsTest {
    @Test
    fun resetKeepsPairingAndLastConnectionButRestoresDrawingDefaults() {
        val prefs = Prefs(RuntimeEnvironment.getApplication())
        val id = prefs.deviceId
        prefs.lastHost = "192.0.2.1"
        prefs.lastPort = 12345
        prefs.setToken(prefs.lastHost, prefs.lastPort, "first")
        prefs.setToken(prefs.lastHost, 12346, "second")
        prefs.outputMode = "mouse"
        prefs.pressureSoftness = 75
        prefs.resetSettings()

        val restored = Prefs(RuntimeEnvironment.getApplication())
        assertEquals(id, restored.deviceId)
        assertEquals("192.0.2.1", restored.lastHost)
        assertEquals(12345, restored.lastPort)
        assertEquals("first", restored.tokenFor(restored.lastHost, restored.lastPort))
        assertEquals("second", restored.tokenFor(restored.lastHost, 12346))
        assertNull(restored.tokenFor("192.0.2.2", 12345))
        assertEquals("pen", restored.outputMode)
        assertEquals(0, restored.pressureSoftness)
    }
}
