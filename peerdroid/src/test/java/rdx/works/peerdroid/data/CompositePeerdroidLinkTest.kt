package rdx.works.peerdroid.data

import com.radixdlt.sargon.P2pLink
import com.radixdlt.sargon.PublicKey
import com.radixdlt.sargon.Signature
import com.radixdlt.sargon.annotation.UsesSampleValues
import com.radixdlt.sargon.samples.sample
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.data.fakes.FakePeerdroidLink
import rdx.works.peerdroid.data.fakes.FakeTransportSettings
import rdx.works.peerdroid.data.fakes.transportProfile
import java.util.concurrent.TimeoutException

@OptIn(UsesSampleValues::class)
class CompositePeerdroidLinkTest {

    private val p2pLink = P2pLink.sample()
    private val linkClient = PeerdroidLink.LinkClientExchangeInteraction(
        publicKey = PublicKey.Ed25519.sample(),
        signature = Signature.Ed25519.sample()
    )

    private var completeLinkingCount = 0

    private fun CompositePeerdroidLink.sendingListener() = object : PeerdroidLink.ConnectionListener {
        override suspend fun completeLinking(connectionId: String): Result<Unit> {
            completeLinkingCount++
            return sendMessage(connectionId, linkClient)
        }
    }

    private fun composite(
        transport: RadixConnectTransport,
        webRtcLink: Lazy<PeerdroidLink>,
        irohLink: Lazy<PeerdroidLink>
    ) = CompositePeerdroidLink(
        webRtcLink = webRtcLink,
        irohLink = irohLink,
        settings = FakeTransportSettings(transport = transport)
    )

    @Test
    fun `in WebRTC mode only the WebRTC link is created and used`() = runTest {
        val webRtc = FakePeerdroidLink { listener -> listener.completeLinking(CONNECTION_ID) }
        var isIrohCreated = false
        val sut = composite(
            transport = RadixConnectTransport.WEBRTC,
            webRtcLink = lazyOf(webRtc),
            irohLink = lazy {
                isIrohCreated = true
                FakePeerdroidLink { Result.success(Unit) }
            }
        )

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertFalse(isIrohCreated)
        assertEquals(listOf(CONNECTION_ID), webRtc.sentMessages)
    }

    @Test
    fun `in iroh mode only the iroh link is used`() = runTest {
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(CONNECTION_ID) }
        val webRtc = FakePeerdroidLink { Result.success(Unit) }
        val sut = composite(RadixConnectTransport.IROH, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertEquals(0, webRtc.addConnectionCount)
        assertEquals(listOf(CONNECTION_ID), iroh.sentMessages)
    }

    @Test
    fun `with both transports the first that connects completes the linking and the other is cancelled`() = runTest {
        val webRtc = FakePeerdroidLink { awaitCancellation() }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(CONNECTION_ID) }
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertTrue(webRtc.wasCancelled)
        assertEquals(listOf(CONNECTION_ID), iroh.sentMessages)
        assertTrue(webRtc.sentMessages.isEmpty())
        assertEquals(1, completeLinkingCount)
    }

    @Test
    fun `only one transport completes the linking`() = runTest {
        val webRtc = FakePeerdroidLink { listener -> listener.completeLinking(CONNECTION_ID) }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(CONNECTION_ID) }
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertEquals(1, completeLinkingCount)
        assertEquals(1, webRtc.sentMessages.size + iroh.sentMessages.size)
    }

    @Test
    fun `when one transport fails the other one can still complete the linking`() = runTest {
        val irohFailed = CompletableDeferred<Unit>()
        val iroh = FakePeerdroidLink {
            irohFailed.complete(Unit)
            Result.failure(TimeoutException("could not reach the connector extension over iroh"))
        }
        val webRtc = FakePeerdroidLink { listener ->
            irohFailed.await()
            listener.completeLinking(CONNECTION_ID)
        }
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertEquals(listOf(CONNECTION_ID), webRtc.sentMessages)
    }

    @Test
    fun `the linking fails when every transport fails`() = runTest {
        val webRtc = FakePeerdroidLink { Result.failure(IllegalStateException("webrtc")) }
        val iroh = FakePeerdroidLink { Result.failure(IllegalStateException("iroh")) }
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isFailure)
        assertEquals(0, completeLinkingCount)
    }

    @Test
    fun `the winner's failure to complete the linking is reported`() = runTest {
        val error = IllegalStateException("could not send the link client message")
        val webRtc = FakePeerdroidLink { awaitCancellation() }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(CONNECTION_ID) }
        val sut = composite(RadixConnectTransport.WEBRTC_AND_IROH, lazyOf(webRtc), lazyOf(iroh))
        val failingListener = object : PeerdroidLink.ConnectionListener {
            override suspend fun completeLinking(connectionId: String): Result<Unit> = Result.failure(error)
        }

        val result = sut.addConnection(p2pLink, transportProfile, failingListener)

        assertEquals(error, result.exceptionOrNull())
        assertTrue(webRtc.wasCancelled)
    }

    companion object {
        private const val CONNECTION_ID = "connection-id"
    }
}
