package com.babylon.wallet.android.data.dapp

import com.babylon.wallet.android.fakes.FakeRadixConnectPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import rdx.works.core.domain.RadixConnectTransport

class RadixConnectTransportSettingsImplTest {

    private val preferences = FakeRadixConnectPreferences()
    private val preferencesManager = preferences.preferencesManager

    @Test
    fun `the default transport is WebRTC with the default relay`() = runTest {
        val sut = RadixConnectTransportSettingsImpl(preferencesManager, areExperimentalFeaturesEnabled = true)

        assertEquals(RadixConnectTransport.WEBRTC, sut.transport.first())
        assertNull(sut.irohRelayUrl.first())
    }

    @Test
    fun `with experimental features the stored settings are used`() = runTest {
        preferencesManager.setRadixConnectTransport(RadixConnectTransport.WEBRTC_AND_IROH)
        preferencesManager.setIrohRelayUrl("https://relay.example.com")
        val sut = RadixConnectTransportSettingsImpl(preferencesManager, areExperimentalFeaturesEnabled = true)

        assertEquals(RadixConnectTransport.WEBRTC_AND_IROH, sut.transport.first())
        assertEquals("https://relay.example.com", sut.irohRelayUrl.first())
    }

    @Test
    fun `without experimental features the stored settings are ignored`() = runTest {
        preferencesManager.setRadixConnectTransport(RadixConnectTransport.IROH)
        preferencesManager.setIrohRelayUrl("https://relay.example.com")
        val sut = RadixConnectTransportSettingsImpl(preferencesManager, areExperimentalFeaturesEnabled = false)

        assertEquals(RadixConnectTransport.WEBRTC, sut.transport.first())
        assertNull(sut.irohRelayUrl.first())
    }
}
