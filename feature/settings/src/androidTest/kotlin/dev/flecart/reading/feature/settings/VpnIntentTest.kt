package dev.flecart.reading.feature.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VpnIntentTest {
    @Test fun opensVpnSettingsFirst() {
        val fired = mutableListOf<Intent>()
        openVpnSettings { fired += it }
        assertEquals(listOf(Settings.ACTION_VPN_SETTINGS), fired.map { it.action })
        assertTrue(fired.single().flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun fallsBackToWirelessSettings() {
        val tried = mutableListOf<String?>()
        openVpnSettings { tried += it.action; if (it.action == Settings.ACTION_VPN_SETTINGS) throw ActivityNotFoundException() }
        assertEquals(listOf(Settings.ACTION_VPN_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS), tried)
    }

    @Test fun returnsFalseWhenNothingHandlesIt() {
        var tries = 0
        val opened = openVpnSettings { tries++; throw ActivityNotFoundException() }
        assertEquals(false, opened)
        assertEquals(3, tries)
    }
}
