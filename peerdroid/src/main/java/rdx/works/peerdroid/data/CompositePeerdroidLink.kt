package rdx.works.peerdroid.data

import com.radixdlt.sargon.P2pLink
import com.radixdlt.sargon.P2pTransportProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import rdx.works.peerdroid.domain.MessageNotSentException
import timber.log.Timber
import java.util.concurrent.atomic.AtomicReference

/**
 * The [PeerdroidLink] the app uses: links a connector extension over the transport(s) selected in
 * [RadixConnectTransportSettings.transport].
 *
 * With both transports enabled they run concurrently: the first one that connects completes the linking (and is the
 * one [sendMessage] uses), and the other one is cancelled and closed. The linking fails only if every transport fails.
 */
internal class CompositePeerdroidLink(
    private val webRtcLink: Lazy<PeerdroidLink>,
    private val irohLink: Lazy<PeerdroidLink>,
    private val settings: RadixConnectTransportSettings
) : PeerdroidLink {

    private val winner = AtomicReference<PeerdroidLink?>(null)

    override suspend fun addConnection(
        p2pLink: P2pLink,
        p2pTransportProfile: P2pTransportProfile,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> {
        winner.set(null)
        val transport = settings.transport.first()
        val links = buildList {
            if (transport.usesWebRtc) add(webRtcLink.value)
            if (transport.usesIroh) add(irohLink.value)
        }

        val singleLink = links.singleOrNull()
        return if (singleLink != null) {
            winner.set(singleLink)
            singleLink.addConnection(p2pLink, p2pTransportProfile, connectionListener)
        } else {
            race(links, p2pLink, p2pTransportProfile, connectionListener)
        }
    }

    override suspend fun sendMessage(
        connectionId: String,
        message: PeerdroidLink.LinkClientExchangeInteraction
    ): Result<Unit> = winner.get()?.sendMessage(connectionId, message)
        ?: Result.failure(MessageNotSentException("no transport is linking connector $connectionId"))

    private suspend fun race(
        links: List<PeerdroidLink>,
        p2pLink: P2pLink,
        p2pTransportProfile: P2pTransportProfile,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> = coroutineScope {
        val attempts = mutableMapOf<PeerdroidLink, Deferred<Result<Unit>>>()
        links.forEach { link ->
            val listener = object : PeerdroidLink.ConnectionListener {
                override suspend fun completeLinking(connectionId: String): Result<Unit> {
                    if (!winner.compareAndSet(null, link)) {
                        return Result.failure(IllegalStateException("the linking was completed over another transport"))
                    }
                    Timber.tag(LOG_TAG).d("${link.javaClass.simpleName} connected first, cancelling the other transports")
                    attempts.filterKeys { it !== link }.values.forEach { attempt -> attempt.cancel() }
                    return connectionListener.completeLinking(connectionId)
                }
            }
            attempts[link] = async(start = CoroutineStart.LAZY) {
                link.addConnection(p2pLink, p2pTransportProfile, listener)
            }
        }
        attempts.values.forEach { attempt -> attempt.start() }

        val results = attempts.mapValues { (_, attempt) -> attempt.awaitUnlessCancelled() }
        winner.get()?.let { results[it] }
            ?: results.values.filterNotNull().firstOrNull()
            ?: Result.failure(IllegalStateException("no transport could link the connector extension"))
    }

    // Null when this attempt was cancelled because another transport won.
    private suspend fun Deferred<Result<Unit>>.awaitUnlessCancelled(): Result<Unit>? = try {
        await()
    } catch (expected: CancellationException) {
        // Rethrows if it is the caller that was cancelled.
        currentCoroutineContext().ensureActive()
        null
    }

    companion object {
        private const val LOG_TAG = "LinkingCE"
    }
}
