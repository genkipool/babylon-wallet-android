package rdx.works.peerdroid.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.data.fakes.FakePeerdroidConnector
import rdx.works.peerdroid.data.fakes.FakeTransportSettings
import rdx.works.peerdroid.data.fakes.password
import rdx.works.peerdroid.data.fakes.transportProfile
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.DataChannelWrapperEvent
import rdx.works.peerdroid.domain.MessageNotSentException
import rdx.works.peerdroid.domain.PeerConnectionStatus

@OptIn(ExperimentalCoroutinesApi::class)
class CompositePeerdroidConnectorTest {

    private val webRtc = FakePeerdroidConnector()
    private val iroh = FakePeerdroidConnector()
    private val settings = FakeTransportSettings()

    private val passwordA = password(seed = 1)
    private val passwordB = password(seed = 2)
    private val idA = ConnectionIdHolder(passwordA).id
    private val idB = ConnectionIdHolder(passwordB).id

    private fun TestScope.composite(transport: RadixConnectTransport): CompositePeerdroidConnector {
        settings.transportState.value = transport
        return CompositePeerdroidConnector(
            webRtcConnector = webRtc,
            irohConnector = iroh,
            settings = settings,
            applicationScope = backgroundScope,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
    }

    @Test
    fun `by default only WebRTC is used`() = runTest {
        val sut = composite(RadixConnectTransport.DEFAULT)

        sut.connectToConnectorExtension(transportProfile, passwordA)
        webRtc.setStatus(idA, PeerConnectionStatus.OPEN)
        val result = sut.sendDataChannelMessageToRemoteClient(idA, "message")

        assertTrue(result.isSuccess)
        assertEquals(listOf(idA), webRtc.connectedIds)
        assertEquals(listOf(idA to "message"), webRtc.sentMessages)
        assertTrue(iroh.connectedIds.isEmpty())
        assertTrue(iroh.sentMessages.isEmpty())
    }

    @Test
    fun `in iroh mode only iroh is used`() = runTest {
        val sut = composite(RadixConnectTransport.IROH)

        sut.connectToConnectorExtension(transportProfile, passwordA)
        iroh.setStatus(idA, PeerConnectionStatus.OPEN)
        sut.sendDataChannelMessageToRemoteClient(idA, "message")

        assertEquals(listOf(idA), iroh.connectedIds)
        assertEquals(listOf(idA to "message"), iroh.sentMessages)
        assertTrue(webRtc.connectedIds.isEmpty())
        assertTrue(webRtc.sentMessages.isEmpty())
    }

    @Test
    fun `with both transports a link is connected on both and succeeds if any connects`() = runTest {
        webRtc.connectResult = Result.failure(IllegalStateException("signaling server unreachable"))
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)

        val result = sut.connectToConnectorExtension(transportProfile, passwordA)

        assertTrue(result.isSuccess)
        assertEquals(listOf(idA), webRtc.connectedIds)
        assertEquals(listOf(idA), iroh.connectedIds)
    }

    @Test
    fun `connecting fails when every transport fails`() = runTest {
        webRtc.connectResult = Result.failure(IllegalStateException("webrtc"))
        iroh.connectResult = Result.failure(IllegalStateException("iroh"))
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)

        val result = sut.connectToConnectorExtension(transportProfile, passwordA)

        assertTrue(result.isFailure)
    }

    @Test
    fun `statuses of both transports are merged per connector`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)

        webRtc.statuses.value = mapOf(idA to PeerConnectionStatus.CLOSED, idB to PeerConnectionStatus.CONNECTING)
        iroh.statuses.value = mapOf(idA to PeerConnectionStatus.OPEN, idB to PeerConnectionStatus.CLOSED)

        assertEquals(
            mapOf(idA to PeerConnectionStatus.OPEN, idB to PeerConnectionStatus.CONNECTING),
            sut.peerConnectionStatus.first()
        )
    }

    @Test
    fun `merging statuses prefers open, then connecting, then closed`() {
        val merged = CompositePeerdroidConnector.mergeStatuses(
            first = mapOf(
                "open-closed" to PeerConnectionStatus.OPEN,
                "connecting-closed" to PeerConnectionStatus.CONNECTING,
                "closed-closed" to PeerConnectionStatus.CLOSED,
                "only-first" to PeerConnectionStatus.CONNECTING
            ),
            second = mapOf(
                "open-closed" to PeerConnectionStatus.CLOSED,
                "connecting-closed" to PeerConnectionStatus.CLOSED,
                "closed-closed" to PeerConnectionStatus.CLOSED,
                "only-second" to PeerConnectionStatus.OPEN
            )
        )

        assertEquals(
            mapOf(
                "open-closed" to PeerConnectionStatus.OPEN,
                "connecting-closed" to PeerConnectionStatus.CONNECTING,
                "closed-closed" to PeerConnectionStatus.CLOSED,
                "only-first" to PeerConnectionStatus.CONNECTING,
                "only-second" to PeerConnectionStatus.OPEN
            ),
            merged
        )
    }

    @Test
    fun `a disabled transport does not contribute to the status`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        sut.connectToConnectorExtension(transportProfile, passwordA)

        iroh.statuses.value = mapOf(idA to PeerConnectionStatus.OPEN)
        iroh.connected.value = true

        assertEquals(emptyMap<String, PeerConnectionStatus>(), sut.peerConnectionStatus.first())
        assertFalse(sut.anyChannelConnected.first())
    }

    @Test
    fun `any channel is connected when one of the enabled transports is`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        assertFalse(sut.anyChannelConnected.first())

        iroh.connected.value = true
        assertTrue(sut.anyChannelConnected.first())

        iroh.connected.value = false
        webRtc.connected.value = true
        assertTrue(sut.anyChannelConnected.first())
    }

    @Test
    fun `incoming messages of both transports are merged`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        val received = mutableListOf<DataChannelWrapperEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sut.dataChannelMessagesFromRemoteClients.toList(received)
        }
        runCurrent()

        val fromWebRtc = DataChannelWrapperEvent.MessageFromRemoteConnectionId(ConnectionIdHolder(idA), "webrtc")
        val fromIroh = DataChannelWrapperEvent.MessageFromRemoteConnectionId(ConnectionIdHolder(idB), "iroh")
        webRtc.messages.emit(fromWebRtc)
        iroh.messages.emit(fromIroh)
        runCurrent()

        assertEquals(listOf(fromWebRtc, fromIroh), received)
    }

    @Test
    fun `with both transports a message goes over iroh when its session is open`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        webRtc.setStatus(idA, PeerConnectionStatus.OPEN)
        iroh.setStatus(idA, PeerConnectionStatus.OPEN)

        val result = sut.sendDataChannelMessageToRemoteClient(idA, "message")

        assertTrue(result.isSuccess)
        assertEquals(listOf(idA to "message"), iroh.sentMessages)
        assertTrue(webRtc.sentMessages.isEmpty())
    }

    @Test
    fun `with both transports a message goes over WebRTC when the iroh session is not open`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        webRtc.setStatus(idA, PeerConnectionStatus.OPEN)
        iroh.setStatus(idA, PeerConnectionStatus.CLOSED)

        val result = sut.sendDataChannelMessageToRemoteClient(idA, "message")

        assertTrue(result.isSuccess)
        assertEquals(listOf(idA to "message"), webRtc.sentMessages)
        assertTrue(iroh.sentMessages.isEmpty())
    }

    @Test
    fun `a message not sent by the preferred transport falls back to the other one`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        iroh.setStatus(idA, PeerConnectionStatus.OPEN)
        // The iroh connection dropped right before sending: nothing was sent.
        iroh.sendResult = { Result.failure(MessageNotSentException("not connected")) }
        webRtc.setStatus(idA, PeerConnectionStatus.OPEN)

        val result = sut.sendDataChannelMessageToRemoteClient(idA, "message")

        assertTrue(result.isSuccess)
        assertEquals(listOf(idA to "message"), webRtc.sentMessages)
    }

    @Test
    fun `a message that may have been delivered is never sent again over the other transport`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        iroh.setStatus(idA, PeerConnectionStatus.OPEN)
        webRtc.setStatus(idA, PeerConnectionStatus.OPEN)
        var irohAttempts = 0
        iroh.sendResult = {
            irohAttempts++
            Result.failure(IllegalStateException("the peer did not confirm the message in time"))
        }

        val result = sut.sendDataChannelMessageToRemoteClient(idA, "message")

        assertTrue(result.isFailure)
        assertEquals(1, irohAttempts)
        assertTrue(webRtc.sentMessages.isEmpty())
    }

    @Test
    fun `a message is sent once to every connected connector`() = runTest {
        val passwordC = password(seed = 3)
        val idC = ConnectionIdHolder(passwordC).id
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)
        webRtc.statuses.value = mapOf(
            idA to PeerConnectionStatus.OPEN,
            idB to PeerConnectionStatus.OPEN,
            idC to PeerConnectionStatus.CLOSED
        )
        iroh.statuses.value = mapOf(
            idA to PeerConnectionStatus.OPEN,
            idB to PeerConnectionStatus.CLOSED,
            idC to PeerConnectionStatus.OPEN
        )

        val result = sut.sendDataChannelMessageToAllRemoteClients("message")

        assertTrue(result.isSuccess)
        assertEquals(setOf(idA to "message", idC to "message"), iroh.sentMessages.toSet())
        assertEquals(listOf(idB to "message"), webRtc.sentMessages)
        assertEquals(3, iroh.sentMessages.size + webRtc.sentMessages.size)
    }

    @Test
    fun `sending to all connectors fails when none is connected`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH)

        val result = sut.sendDataChannelMessageToAllRemoteClients("message")

        assertTrue(result.exceptionOrNull() is MessageNotSentException)
    }

    @Test
    fun `enabling iroh connects every requested link over iroh`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        sut.connectToConnectorExtension(transportProfile, passwordA)
        sut.connectToConnectorExtension(transportProfile, passwordB)

        settings.transportState.value = RadixConnectTransport.WEBRTC_AND_IROH
        runCurrent()

        assertEquals(listOf(idA, idB), iroh.connectedIds)
        assertTrue(webRtc.deletedIds.isEmpty())
        assertEquals(listOf(idA, idB), webRtc.connectedIds)
    }

    @Test
    fun `switching from WebRTC to iroh shuts WebRTC down and connects the links over iroh`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        sut.connectToConnectorExtension(transportProfile, passwordA)

        settings.transportState.value = RadixConnectTransport.IROH
        runCurrent()

        // Removed link by link and awaited, rather than with an asynchronous terminate.
        assertEquals(listOf(idA), webRtc.deletedIds)
        assertTrue(webRtc.connectedIds.isEmpty())
        assertEquals(listOf(idA), iroh.connectedIds)

        settings.transportState.value = RadixConnectTransport.WEBRTC
        runCurrent()

        assertEquals(listOf(idA), iroh.deletedIds)
        assertTrue(iroh.connectedIds.isEmpty())
        assertEquals(listOf(idA), webRtc.connectedIds)
    }

    @Test
    fun `quick switches back and forth leave the final transport connected`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        sut.connectToConnectorExtension(transportProfile, passwordA)

        settings.transportState.value = RadixConnectTransport.IROH
        settings.transportState.value = RadixConnectTransport.WEBRTC
        runCurrent()

        assertEquals(listOf(idA), webRtc.connectedIds)
        assertTrue(iroh.connectedIds.isEmpty())
    }

    @Test
    fun `deleted links are not connected when a transport is enabled`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        sut.connectToConnectorExtension(transportProfile, passwordA)
        sut.connectToConnectorExtension(transportProfile, passwordB)

        sut.deleteConnector(ConnectionIdHolder(passwordA))
        settings.transportState.value = RadixConnectTransport.IROH
        runCurrent()

        // A by the delete (on both transports), then B because WebRTC was disabled.
        assertEquals(listOf(idA, idB), webRtc.deletedIds)
        assertEquals(listOf(idA), iroh.deletedIds)
        assertEquals(listOf(idB), iroh.connectedIds)
    }

    @Test
    fun `a link deleted while it is being connected ends up disconnected`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        val signalingServer = CompletableDeferred<Unit>()
        webRtc.connectGate = signalingServer

        val connecting = async { sut.connectToConnectorExtension(transportProfile, passwordA) }
        runCurrent()
        // Not held up by the connection in progress.
        sut.deleteConnector(ConnectionIdHolder(passwordA))
        signalingServer.complete(Unit)
        connecting.await()

        assertTrue(webRtc.connectedIds.isEmpty())
    }

    @Test
    fun `switching transports is not held up by a connection in progress`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        val signalingServer = CompletableDeferred<Unit>()
        webRtc.connectGate = signalingServer

        val connecting = async { sut.connectToConnectorExtension(transportProfile, passwordA) }
        runCurrent()
        settings.transportState.value = RadixConnectTransport.IROH
        runCurrent()

        assertEquals(listOf(idA), iroh.connectedIds)

        signalingServer.complete(Unit)
        connecting.await()

        // The WebRTC connection that completed after the switch is removed again.
        assertTrue(webRtc.connectedIds.isEmpty())
    }

    @Test
    fun `terminated links are not connected when a transport is enabled`() = runTest {
        val sut = composite(RadixConnectTransport.WEBRTC)
        sut.connectToConnectorExtension(transportProfile, passwordA)

        sut.terminateConnectionToConnectorExtension()
        settings.transportState.value = RadixConnectTransport.IROH
        runCurrent()

        assertTrue(iroh.connectedIds.isEmpty())
    }

    @Test
    fun `a link requested before the mode is known follows the stored mode`() = runTest {
        settings.transportState.value = RadixConnectTransport.IROH
        // An application scope that has not started collecting the settings yet.
        val notStartedScope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val sut = CompositePeerdroidConnector(
            webRtcConnector = webRtc,
            irohConnector = iroh,
            settings = settings,
            applicationScope = notStartedScope,
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        sut.connectToConnectorExtension(transportProfile, passwordA)

        assertEquals(listOf(idA), iroh.connectedIds)
        assertTrue(webRtc.connectedIds.isEmpty())
        notStartedScope.cancel()
    }
}
