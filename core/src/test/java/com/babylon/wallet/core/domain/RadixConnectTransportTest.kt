package com.babylon.wallet.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rdx.works.core.domain.RadixConnectTransport

class RadixConnectTransportTest {

    @Test
    fun `the default transport is WebRTC`() {
        assertEquals(RadixConnectTransport.WEBRTC, RadixConnectTransport.DEFAULT)
    }

    @Test
    fun `every transport round trips through its literal`() {
        RadixConnectTransport.entries.forEach { transport ->
            assertEquals(transport, RadixConnectTransport.fromLiteral(transport.toLiteral()))
        }
    }

    @Test
    fun `literals are stable`() {
        assertEquals("webrtc", RadixConnectTransport.WEBRTC.toLiteral())
        assertEquals("iroh", RadixConnectTransport.IROH.toLiteral())
        assertEquals("webrtc_and_iroh", RadixConnectTransport.WEBRTC_AND_IROH.toLiteral())
    }

    @Test
    fun `missing or unknown literals fall back to the default`() {
        assertEquals(RadixConnectTransport.DEFAULT, RadixConnectTransport.fromLiteral(null))
        assertEquals(RadixConnectTransport.DEFAULT, RadixConnectTransport.fromLiteral(""))
        assertEquals(RadixConnectTransport.DEFAULT, RadixConnectTransport.fromLiteral("carrier_pigeon"))
    }

    @Test
    fun `transports report which connections they use`() {
        assertTrue(RadixConnectTransport.WEBRTC.usesWebRtc)
        assertFalse(RadixConnectTransport.WEBRTC.usesIroh)

        assertFalse(RadixConnectTransport.IROH.usesWebRtc)
        assertTrue(RadixConnectTransport.IROH.usesIroh)

        assertTrue(RadixConnectTransport.WEBRTC_AND_IROH.usesWebRtc)
        assertTrue(RadixConnectTransport.WEBRTC_AND_IROH.usesIroh)
    }
}
