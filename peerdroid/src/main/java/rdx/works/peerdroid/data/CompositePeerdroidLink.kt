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
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.MessageNotSentException
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * The [PeerdroidLink] the app uses: links a connector extension over the transports of
 * [TransportPolicy.linkingTransports].
 *
 * The transports run concurrently: the first one that connects completes the linking (and is the one [sendMessage]
 * uses), and the others are cancelled and closed. The linking fails only if every transport fails. When iroh
 * connected (first or not) the link is remembered as supporting iroh.
 */
internal class CompositePeerdroidLink(
    private val links: Map<PeerdroidTransport, Lazy<PeerdroidLink>>,
    private val settings: RadixConnectTransportSettings
) : PeerdroidLink {

    private val winner = AtomicReference<PeerdroidLink?>(null)

    override suspend fun addConnection(
        p2pLink: P2pLink,
        p2pTransportProfile: P2pTransportProfile,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> {
        winner.set(null)
        val connectionId = ConnectionIdHolder(p2pLink)
        val policy = TransportPolicy(
            mode = settings.transport.first(),
            irohCapableConnectionIds = settings.irohCapableConnectionIds.first()
        )
        val wasIrohCapable = connectionId.id in policy.irohCapableConnectionIds
        val connectedTransports = ConcurrentHashMap.newKeySet<PeerdroidTransport>()

        val result = race(
            transports = policy.linkingTransports().filter { it in links.keys },
            connectedTransports = connectedTransports,
            onWon = { transport ->
                // Before the link is saved, so that its first connection uses iroh right away.
                if (transport == PeerdroidTransport.IROH) remember(connectionId)
            },
            p2pLink = p2pLink,
            p2pTransportProfile = p2pTransportProfile,
            connectionListener = connectionListener
        )

        when {
            result.isSuccess && PeerdroidTransport.IROH in connectedTransports -> remember(connectionId)
            // Remembered when iroh won, but the link was not saved after all.
            result.isFailure && !wasIrohCapable && PeerdroidTransport.IROH in connectedTransports -> forget(connectionId)
        }
        return result
    }

    override suspend fun sendMessage(
        connectionId: String,
        message: PeerdroidLink.LinkClientExchangeInteraction
    ): Result<Unit> = winner.get()?.sendMessage(connectionId, message)
        ?: Result.failure(MessageNotSentException("no transport is linking connector $connectionId"))

    @Suppress("LongParameterList")
    private suspend fun race(
        transports: List<PeerdroidTransport>,
        connectedTransports: MutableSet<PeerdroidTransport>,
        onWon: suspend (PeerdroidTransport) -> Unit,
        p2pLink: P2pLink,
        p2pTransportProfile: P2pTransportProfile,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> = coroutineScope {
        val attempts = mutableMapOf<PeerdroidLink, Deferred<Result<Unit>>>()
        transports.forEach { transport ->
            val link = links.getValue(transport).value
            val listener = object : PeerdroidLink.ConnectionListener {
                override suspend fun completeLinking(connectionId: String): Result<Unit> {
                    connectedTransports += transport
                    if (!winner.compareAndSet(null, link)) {
                        return Result.failure(IllegalStateException("the linking was completed over another transport"))
                    }
                    Timber.tag(LOG_TAG).d("$transport connected first, cancelling the other transports")
                    attempts.filterKeys { it !== link }.values.forEach { attempt -> attempt.cancel() }
                    onWon(transport)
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

    private suspend fun remember(connectionId: ConnectionIdHolder) {
        runCatchingCancellable { settings.rememberIrohSupport(connectionId) }
            .onFailure { error -> Timber.tag(LOG_TAG).w("failed to remember iroh support: ${error.javaClass.simpleName}") }
    }

    private suspend fun forget(connectionId: ConnectionIdHolder) {
        runCatchingCancellable { settings.forgetLink(connectionId) }
            .onFailure { error -> Timber.tag(LOG_TAG).w("failed to forget iroh support: ${error.javaClass.simpleName}") }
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
