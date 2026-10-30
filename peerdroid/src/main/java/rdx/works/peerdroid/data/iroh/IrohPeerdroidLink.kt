package rdx.works.peerdroid.data.iroh

import com.radixdlt.sargon.P2pLink
import com.radixdlt.sargon.P2pTransportProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import rdx.works.peerdroid.data.PeerdroidLink
import rdx.works.peerdroid.data.RadixConnectTransportSettings
import rdx.works.peerdroid.data.runCatchingCancellable
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.MessageNotSentException
import rdx.works.peerdroid.domain.shortId
import timber.log.Timber
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Links a connector extension over iroh: starts a wallet session for the scanned password, waits until the
 * extension's pairing popup (which runs the connector end of the same link) is connected, and lets the caller send
 * the `linkClient` message through [sendMessage]. The session is closed once the linking completes or fails.
 */
internal class IrohPeerdroidLink(
    private val sessionFactory: IrohSessionFactory,
    private val irohConnector: IrohConnector,
    private val settings: RadixConnectTransportSettings,
    private val ioDispatcher: CoroutineDispatcher,
    private val connectTimeout: Duration = CONNECT_TIMEOUT
) : PeerdroidLink {

    private class LinkingSession(val connectionId: String, val handle: IrohSessionHandle)

    private val linkingSession = AtomicReference<LinkingSession?>(null)

    override suspend fun addConnection(
        p2pLink: P2pLink,
        p2pTransportProfile: P2pTransportProfile,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> = withContext(ioDispatcher) {
        val connectionId = ConnectionIdHolder(p2pLink)
        Timber.tag(LOG_TAG).d("🧊 ${connectionId.shortId} start linking over iroh")
        // The linking session has the same endpoint key as the regular session of this link (when re-linking an
        // existing connector, or when the link is saved before this session is closed): keep that one stopped.
        irohConnector.withSessionPaused(connectionId) {
            link(p2pLink = p2pLink, connectionId = connectionId, connectionListener = connectionListener)
        }
    }

    override suspend fun sendMessage(
        connectionId: String,
        message: PeerdroidLink.LinkClientExchangeInteraction
    ): Result<Unit> {
        val session = linkingSession.get()?.takeIf { it.connectionId == connectionId }
            ?: return Result.failure(MessageNotSentException("no iroh linking session for connector $connectionId"))

        Timber.tag(LOG_TAG).d("🧊 sending the link client message to the connector extension")
        return runCatchingCancellable { session.handle.send(Json.encodeToString(message)) }.onFailure { error ->
            Timber.tag(LOG_TAG).w("🧊 failed to send the link client message (${error.describe()}): ${session.summary()}")
        }
    }

    private suspend fun link(
        p2pLink: P2pLink,
        connectionId: ConnectionIdHolder,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> {
        val handle = runCatchingCancellable {
            val relayUrl = sessionFactory.resolveRelayUrl(settings.irohRelayUrl.first())
            sessionFactory.startWalletSession(password = p2pLink.connectionPassword, relayUrl = relayUrl)
        }.getOrElse { error ->
            Timber.tag(LOG_TAG).w("🧊 ${connectionId.shortId} failed to start the iroh linking session: ${error.describe()}")
            return Result.failure(error)
        }

        return completeLinking(
            session = LinkingSession(connectionId = connectionId.id, handle = handle),
            connectionListener = connectionListener
        )
    }

    private suspend fun completeLinking(
        session: LinkingSession,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> = coroutineScope {
        val isConnected = CompletableDeferred<Boolean>()
        // The one reader of the session's events, until the session is shut down.
        launch { readEvents(session, isConnected) }
        try {
            completeLinkingOnceConnected(session, isConnected, connectionListener)
        } finally {
            linkingSession.compareAndSet(session, null)
            shutDown(session.handle)
        }
    }

    private suspend fun completeLinkingOnceConnected(
        session: LinkingSession,
        isConnected: Deferred<Boolean>,
        connectionListener: PeerdroidLink.ConnectionListener
    ): Result<Unit> {
        if (withTimeoutOrNull(connectTimeout) { isConnected.await() } != true) {
            Timber.tag(LOG_TAG).w("🧊 could not reach the connector extension over iroh: ${session.summary()}")
            return Result.failure(TimeoutException("could not reach the connector extension over iroh within $connectTimeout"))
        }

        Timber.tag(LOG_TAG).i("🧊 connected to the connector extension over iroh: ${session.summary()}")
        linkingSession.set(session)
        return connectionListener.completeLinking(session.connectionId).onFailure { error ->
            Timber.tag(LOG_TAG).w("🧊 failed to complete the linking over iroh (${error.describe()}): ${session.summary()}")
        }
    }

    // The library's one-line snapshot (short endpoint ids, relay, last error...): no secrets.
    private fun LinkingSession.summary(): String = runCatchingCancellable { handle.diagnostics().summary }
        .getOrElse { error -> "no diagnostics (${error.javaClass.simpleName})" }

    private fun Throwable.describe(): String = "${javaClass.simpleName} ${message.orEmpty()}".trim()

    // Completes [isConnected] with true once connected, or with false if the session ends first. A message taken here
    // is confirmed to the connector extension (e.g. a dApp request sent right after the linking, on this connection):
    // it goes to the incoming messages of the link like any other, never dropped.
    private suspend fun readEvents(session: LinkingSession, isConnected: CompletableDeferred<Boolean>) {
        runCatchingCancellable {
            var event = session.handle.nextEvent()
            while (event != null) {
                when (event) {
                    is IrohEvent.StateChanged -> if (event.status == IrohConnectionStatus.CONNECTED) isConnected.complete(true)
                    is IrohEvent.Message -> irohConnector.deliverReceivedMessage(
                        connectionId = ConnectionIdHolder(session.connectionId),
                        message = event.message
                    )
                }
                event = session.handle.nextEvent()
            }
        }
        isConnected.complete(false)
    }

    private suspend fun shutDown(handle: IrohSessionHandle) {
        withContext(NonCancellable) {
            runCatchingCancellable { handle.shutdownAndClose() }
        }
    }

    companion object {
        private const val LOG_TAG = "LinkingCE"

        // Covers a few dial attempts of the session (each one may take up to 20 s).
        private val CONNECT_TIMEOUT = 60.seconds
    }
}
