package rdx.works.peerdroid.data

import com.radixdlt.sargon.P2pLink
import com.radixdlt.sargon.PublicKey
import com.radixdlt.sargon.Signature
import com.radixdlt.sargon.annotation.UsesSampleValues
import com.radixdlt.sargon.samples.sample
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.data.fakes.FakePeerdroidLink
import rdx.works.peerdroid.data.fakes.FakeTransportSettings
import rdx.works.peerdroid.data.fakes.transportProfile
import rdx.works.peerdroid.domain.ConnectionIdHolder
import java.util.concurrent.TimeoutException

@OptIn(UsesSampleValues::class)
class CompositePeerdroidLinkTest {

    private val p2pLink = P2pLink.sample()
    private val connectionId = ConnectionIdHolder(p2pLink).id
    private val linkClient = PeerdroidLink.LinkClientExchangeInteraction(
        publicKey = PublicKey.Ed25519.sample(),
        signature = Signature.Ed25519.sample()
    )
    private val settings = FakeTransportSettings()

    private var completeLinkingCount = 0

    // What the use case does: send the link client message, then save the link.
    private fun CompositePeerdroidLink.sendingListener(
        onLinkSaved: () -> Result<Unit> = { Result.success(Unit) }
    ) = object : PeerdroidLink.ConnectionListener {
        override suspend fun completeLinking(connectionId: String): Result<Unit> {
            completeLinkingCount++
            return sendMessage(connectionId, linkClient).mapCatching { onLinkSaved().getOrThrow() }
        }
    }

    private fun composite(
        transport: RadixConnectTransport,
        webRtcLink: Lazy<PeerdroidLink>,
        irohLink: Lazy<PeerdroidLink>,
        irohCapable: Set<String> = emptySet()
    ): CompositePeerdroidLink {
        settings.transportState.value = transport
        settings.irohCapableState.value = irohCapable
        return CompositePeerdroidLink(
            links = mapOf(PeerdroidTransport.WEBRTC to webRtcLink, PeerdroidTransport.IROH to irohLink),
            settings = settings
        )
    }

    @Test
    fun `in WebRTC mode only the WebRTC link is created and used`() = runTest {
        val webRtc = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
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
        assertEquals(listOf(connectionId), webRtc.sentMessages)
        assertTrue(settings.remembered.isEmpty())
    }

    @Test
    fun `in iroh mode only the iroh link is used, and the link is remembered as supporting iroh`() = runTest {
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val webRtc = FakePeerdroidLink { Result.success(Unit) }
        val sut = composite(RadixConnectTransport.IROH, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertEquals(0, webRtc.addConnectionCount)
        assertEquals(listOf(connectionId), iroh.sentMessages)
        assertEquals(setOf(connectionId), settings.irohCapableState.value)
    }

    @Test
    fun `in automatic mode iroh connecting first wins and the link supports iroh before it is saved`() = runTest {
        val webRtc = FakePeerdroidLink { awaitCancellation() }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))
        var supportsIrohWhenSaved = false

        val result = sut.addConnection(
            p2pLink,
            transportProfile,
            sut.sendingListener(onLinkSaved = {
                supportsIrohWhenSaved = connectionId in settings.irohCapableState.value
                Result.success(Unit)
            })
        )

        assertTrue(result.isSuccess)
        assertTrue(webRtc.wasCancelledOrNeverStarted)
        assertEquals(listOf(connectionId), iroh.sentMessages)
        assertTrue(webRtc.sentMessages.isEmpty())
        assertEquals(1, completeLinkingCount)
        assertTrue(supportsIrohWhenSaved)
    }

    @Test
    fun `in automatic mode WebRTC connecting first wins and nothing is learned about iroh`() = runTest {
        val webRtc = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val iroh = FakePeerdroidLink { awaitCancellation() }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertTrue(iroh.wasCancelledOrNeverStarted)
        assertEquals(listOf(connectionId), webRtc.sentMessages)
        assertTrue(settings.irohCapableState.value.isEmpty())
    }

    @Test
    fun `a link whose iroh attempt also connected is remembered as supporting iroh`() = runTest {
        val irohConnected = CompletableDeferred<Unit>()
        // iroh connects at the same time as WebRTC wins, too late to be cancelled.
        val iroh = FakePeerdroidLink { listener ->
            withContext(NonCancellable) {
                irohConnected.await()
                listener.completeLinking(connectionId)
            }
        }
        val webRtc = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(
            p2pLink,
            transportProfile,
            sut.sendingListener(onLinkSaved = {
                irohConnected.complete(Unit)
                Result.success(Unit)
            })
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(connectionId), webRtc.sentMessages)
        assertEquals(1, completeLinkingCount)
        assertEquals(setOf(connectionId), settings.irohCapableState.value)
    }

    @Test
    fun `a new link that could not be saved after iroh won is not remembered`() = runTest {
        val webRtc = FakePeerdroidLink { awaitCancellation() }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(
            p2pLink,
            transportProfile,
            sut.sendingListener(onLinkSaved = { Result.failure(IllegalStateException("could not save the link")) })
        )

        assertTrue(result.isFailure)
        assertTrue(settings.irohCapableState.value.isEmpty())
    }

    @Test
    fun `a failed re-link keeps what was known about the link`() = runTest {
        val webRtc = FakePeerdroidLink { awaitCancellation() }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh), irohCapable = setOf(connectionId))

        val result = sut.addConnection(
            p2pLink,
            transportProfile,
            sut.sendingListener(onLinkSaved = { Result.failure(IllegalStateException("could not save the link")) })
        )

        assertTrue(result.isFailure)
        assertEquals(setOf(connectionId), settings.irohCapableState.value)
    }

    @Test
    fun `only one transport completes the linking`() = runTest {
        val webRtc = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))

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
            listener.completeLinking(connectionId)
        }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isSuccess)
        assertEquals(listOf(connectionId), webRtc.sentMessages)
    }

    @Test
    fun `the linking fails when every transport fails`() = runTest {
        val webRtc = FakePeerdroidLink { Result.failure(IllegalStateException("webrtc")) }
        val iroh = FakePeerdroidLink { Result.failure(IllegalStateException("iroh")) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))

        val result = sut.addConnection(p2pLink, transportProfile, sut.sendingListener())

        assertTrue(result.isFailure)
        assertEquals(0, completeLinkingCount)
    }

    @Test
    fun `the winner's failure to complete the linking is reported`() = runTest {
        val error = IllegalStateException("could not send the link client message")
        val webRtc = FakePeerdroidLink { awaitCancellation() }
        val iroh = FakePeerdroidLink { listener -> listener.completeLinking(connectionId) }
        val sut = composite(RadixConnectTransport.AUTOMATIC, lazyOf(webRtc), lazyOf(iroh))
        val failingListener = object : PeerdroidLink.ConnectionListener {
            override suspend fun completeLinking(connectionId: String): Result<Unit> = Result.failure(error)
        }

        val result = sut.addConnection(p2pLink, transportProfile, failingListener)

        assertEquals(error, result.exceptionOrNull())
        assertTrue(webRtc.wasCancelledOrNeverStarted)
    }
}
