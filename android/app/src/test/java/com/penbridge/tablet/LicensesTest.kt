package com.penbridge.tablet

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The APK must ship the licenses of the bundled third-party code (Apache 2.0). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LicensesTest {
    @Test
    fun licensesAssetIsComplete() {
        val text = RuntimeEnvironment.getApplication().assets.open("licenses.txt").bufferedReader().use { it.readText() }
        for (want in listOf("BSD 3-Clause License", "Kotlin Standard Library", "Apache License", "END OF TERMS AND CONDITIONS")) {
            assertTrue("licenses.txt is missing '$want'", text.contains(want))
        }
    }
}
