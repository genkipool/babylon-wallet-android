package rdx.works.peerdroid.data

import com.radixdlt.sargon.P2pTransportProfile
import com.radixdlt.sargon.RadixConnectPassword
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.DataChannelWrapperEvent
import rdx.works.peerdroid.domain.MessageNotSentException
import rdx.works.peerdroid.domain.PeerConnectionStatus
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * The [PeerdroidConnector] the app uses: drives the WebRTC and the iroh transports according to
 * [RadixConnectTransportSettings.transport], switching them on and off at runtime.
 *
 * - Incoming messages of both transports are merged.
 * - The status of a connector is [PeerConnectionStatus.OPEN] if any transport is open, else
 *   [PeerConnectionStatus.CONNECTING] if any is connecting, else [PeerConnectionStatus.CLOSED].
 * - A message is sent once per connector: over iroh if its iroh session is open, otherwise over WebRTC. It is sent
 *   over the other transport only when the first one reported that it did not send it at all
 *   ([MessageNotSentException]), never when it may have been delivered.
 */
internal class CompositePeerdroidConnector(
    private val webRtcConnector: PeerdroidConnector,
    private val irohConnector: PeerdroidConnector,
    private val settings: RadixConnectTransportSettings,
    private val applicationScope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher
) : PeerdroidConnector {

    // Not a data class: it holds the password, which must never end up in a log through toString().
    private class LinkRequest(val p2pTransportProfile: P2pTransportProfile, val password: RadixConnectPassword)

    // Keeps the requested links and the active transport consistent with each other. Never held across network I/O.
    private val mutex = Mutex()

    // Every link requested through connectToConnectorExtension, so that a transport enabled later can connect it.
    private val requestedLinks = ConcurrentHashMap<ConnectionIdHolder, LinkRequest>()

    // The transport mode the connections follow; null until known. Written while holding the mutex.
    private val activeTransport = MutableStateFlow<RadixConnectTransport?>(null)

    override val anyChannelConnected: Flow<Boolean> = combine(
        activeTransport,
        webRtcConnector.anyChannelConnected,
        irohConnector.anyChannelConnected
    ) { transport, isWebRtcConnected, isIrohConnected ->
        (transport.includesWebRtc() && isWebRtcConnected) || (transport.includesIroh() && isIrohConnected)
    }.distinctUntilChanged()

    override val peerConnectionStatus: Flow<Map<String, PeerConnectionStatus>> = combine(
        activeTransport,
        webRtcConnector.peerConnectionStatus,
        irohConnector.peerConnectionStatus
    ) { transport, webRtcStatuses, irohStatuses ->
        mergeStatuses(
            first = if (transport.includesWebRtc()) webRtcStatuses else emptyMap(),
            second = if (transport.includesIroh()) irohStatuses else emptyMap()
        )
    }.distinctUntilChanged()

    override val dataChannelMessagesFromRemoteClients: SharedFlow<DataChannelWrapperEvent> = merge(
        webRtcConnector.dataChannelMessagesFromRemoteClients,
        irohConnector.dataChannelMessagesFromRemoteClients
    ).shareIn(scope = applicationScope, started = SharingStarted.WhileSubscribed())

    init {
        applicationScope.launch(ioDispatcher) {
            settings.transport
                .distinctUntilChanged()
                .collect { transport -> applyTransport(transport) }
        }
    }

    override suspend fun connectToConnectorExtension(
        p2pTransportProfile: P2pTransportProfile,
        encryptionKey: RadixConnectPassword
    ): Result<Unit> {
        val connectionId = ConnectionIdHolder(encryptionKey)
        val request = LinkRequest(p2pTransportProfile = p2pTransportProfile, password = encryptionKey)
        val transport = mutex.withLock {
            requestedLinks[connectionId] = request
            resolveTransport()
        }
        return connectStillWanted(connectors = transport.connectors(), connectionId = connectionId, request = request)
    }

    override suspend fun deleteConnector(connectionId: ConnectionIdHolder) {
        mutex.withLock { requestedLinks.remove(connectionId) }
        // Both, whatever the current mode: removes anything left over from a previous mode too.
        webRtcConnector.deleteConnector(connectionId)
        irohConnector.deleteConnector(connectionId)
    }

    override fun terminateConnectionToConnectorExtension() {
        // Synchronously, like the transports do, so that links connected right after this call are kept.
        requestedLinks.clear()
        webRtcConnector.terminateConnectionToConnectorExtension()
        irohConnector.terminateConnectionToConnectorExtension()
    }

    override suspend fun sendDataChannelMessageToRemoteClient(remoteConnectorId: String, message: String): Result<Unit> {
        val transport = currentTransport()
        return when {
            !transport.usesIroh -> webRtcConnector.sendDataChannelMessageToRemoteClient(remoteConnectorId, message)
            !transport.usesWebRtc -> irohConnector.sendDataChannelMessageToRemoteClient(remoteConnectorId, message)
            else -> sendOverPreferredTransport(remoteConnectorId, message)
        }
    }

    override suspend fun sendDataChannelMessageToAllRemoteClients(message: String): Result<Unit> {
        val transport = currentTransport()
        return when {
            !transport.usesIroh -> webRtcConnector.sendDataChannelMessageToAllRemoteClients(message)
            !transport.usesWebRtc -> irohConnector.sendDataChannelMessageToAllRemoteClients(message)
            else -> sendToAllOverPreferredTransports(message)
        }
    }

    private suspend fun sendToAllOverPreferredTransports(message: String): Result<Unit> {
        val openConnectorIds = webRtcConnector.peerConnectionStatus.first().openIds() +
            irohConnector.peerConnectionStatus.first().openIds()
        if (openConnectorIds.isEmpty()) {
            Timber.e("📯 failed to send message to all remote clients: none is connected❗")
            return Result.failure(MessageNotSentException("no connector is connected"))
        }

        val results = coroutineScope {
            openConnectorIds.map { connectorId -> async { sendOverPreferredTransport(connectorId, message) } }.awaitAll()
        }
        return if (results.any { it.isSuccess }) {
            Result.success(Unit)
        } else {
            Timber.e("📯 failed to send message to all remote clients❗")
            results.first()
        }
    }

    private suspend fun sendOverPreferredTransport(connectorId: String, message: String): Result<Unit> {
        val isIrohOpen = irohConnector.peerConnectionStatus.first()[connectorId] == PeerConnectionStatus.OPEN
        val (preferred, fallback) = if (isIrohOpen) {
            irohConnector to webRtcConnector
        } else {
            webRtcConnector to irohConnector
        }

        val result = preferred.sendDataChannelMessageToRemoteClient(connectorId, message)
        return if (result.exceptionOrNull() is MessageNotSentException) {
            fallback.sendDataChannelMessageToRemoteClient(connectorId, message)
        } else {
            result
        }
    }

    // Called for one transport change at a time (the settings are collected sequentially).
    private suspend fun applyTransport(transport: RadixConnectTransport) {
        val (previous, links) = mutex.withLock {
            val previous = activeTransport.value
            activeTransport.value = transport
            previous to requestedLinks.toMap()
        }
        // Nothing was connected before the mode was known: connectToConnectorExtension resolves it first.
        if (previous == null || previous == transport) return

        Timber.d("⚙️ Radix Connect transport changed from $previous to $transport")
        // Link by link and awaited (a terminate would finish asynchronously), so that a transport enabled again
        // right after starts from a clean state.
        val disabledConnectors = previous.connectors() - transport.connectors().toSet()
        disabledConnectors.forEach { connector -> links.keys.forEach { connectionId -> connector.deleteConnector(connectionId) } }

        val enabledConnectors = transport.connectors() - previous.connectors().toSet()
        if (enabledConnectors.isNotEmpty()) {
            links.forEach { (connectionId, request) -> connectStillWanted(enabledConnectors, connectionId, request) }
        }
    }

    // Connects without holding the mutex, then undoes it on the connectors that are no longer wanted because the
    // link was deleted (or terminated), or the transport disabled, in the meantime.
    private suspend fun connectStillWanted(
        connectors: List<PeerdroidConnector>,
        connectionId: ConnectionIdHolder,
        request: LinkRequest
    ): Result<Unit> {
        val result = connect(connectors, request)
        val isRequested = requestedLinks.containsKey(connectionId)
        val transport = activeTransport.value
        connectors
            .filter { connector -> !isRequested || (transport != null && connector !in transport.connectors()) }
            .forEach { connector -> connector.deleteConnector(connectionId) }
        return result
    }

    // Succeeds if any of the transports connected.
    private suspend fun connect(connectors: List<PeerdroidConnector>, request: LinkRequest): Result<Unit> {
        val results = if (connectors.size == 1) {
            listOf(connectors.single().connectToConnectorExtension(request.p2pTransportProfile, request.password))
        } else {
            coroutineScope {
                connectors.map { connector ->
                    async { connector.connectToConnectorExtension(request.p2pTransportProfile, request.password) }
                }.awaitAll()
            }
        }
        return results.firstOrNull { it.isSuccess } ?: results.first()
    }

    // Requires the mutex.
    private suspend fun resolveTransport(): RadixConnectTransport = activeTransport.value
        ?: settings.transport.first().also { transport -> activeTransport.value = transport }

    private suspend fun currentTransport(): RadixConnectTransport = activeTransport.value ?: settings.transport.first()

    private fun RadixConnectTransport.connectors(): List<PeerdroidConnector> = buildList {
        if (usesWebRtc) add(webRtcConnector)
        if (usesIroh) add(irohConnector)
    }

    companion object {

        internal fun mergeStatuses(
            first: Map<String, PeerConnectionStatus>,
            second: Map<String, PeerConnectionStatus>
        ): Map<String, PeerConnectionStatus> = (first.keys + second.keys).associateWith { connectorId ->
            val statuses = listOfNotNull(first[connectorId], second[connectorId])
            when {
                PeerConnectionStatus.OPEN in statuses -> PeerConnectionStatus.OPEN
                PeerConnectionStatus.CONNECTING in statuses -> PeerConnectionStatus.CONNECTING
                else -> PeerConnectionStatus.CLOSED
            }
        }
    }
}

// While the mode is not known yet nothing is connected: report whatever the transports report.
private fun RadixConnectTransport?.includesWebRtc() = this?.usesWebRtc ?: true

private fun RadixConnectTransport?.includesIroh() = this?.usesIroh ?: true

private fun Map<String, PeerConnectionStatus>.openIds(): Set<String> = filterValues { it == PeerConnectionStatus.OPEN }.keys
