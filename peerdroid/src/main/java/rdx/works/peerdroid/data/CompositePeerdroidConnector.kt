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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.DataChannelWrapperEvent
import rdx.works.peerdroid.domain.LinkDiagnostics
import rdx.works.peerdroid.domain.MessageNotSentException
import rdx.works.peerdroid.domain.PeerConnectionStatus
import rdx.works.peerdroid.domain.RadixConnectDiagnostics
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * The [PeerdroidConnector] the app uses: connects every link over the transports its [TransportPolicy] gives it
 * (from [RadixConnectTransportSettings.transport] and the links known to support iroh), and follows the policy when
 * it changes at runtime.
 *
 * - Incoming messages of all transports are merged.
 * - The status of a connector merges the statuses of its transports: [PeerConnectionStatus.OPEN] if any is open,
 *   else [PeerConnectionStatus.CONNECTING] if any is connecting, else [PeerConnectionStatus.CLOSED].
 * - A message is sent once per connector: over its connected transports first, in [PeerdroidTransport] order. The
 *   next transport is tried only when the previous one did not send it at all ([MessageNotSentException]), never
 *   when it may have been delivered.
 * - A link becomes known to support iroh as soon as its iroh session connects, whatever the mode.
 * - Its lock is never held across network I/O.
 */
internal class CompositePeerdroidConnector(
    private val connectors: Map<PeerdroidTransport, PeerdroidConnector>,
    private val settings: RadixConnectTransportSettings,
    private val applicationScope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher
) : PeerdroidConnector, RadixConnectDiagnostics {

    // Not a data class: it holds the password, which must never end up in a log through toString().
    private class LinkRequest(val p2pTransportProfile: P2pTransportProfile, val password: RadixConnectPassword)

    // Keeps the requested links and the active policy consistent with each other. Never held across network I/O.
    private val mutex = Mutex()

    // Every link requested through connectToConnectorExtension, so that a transport enabled later can connect it.
    private val requestedLinks = ConcurrentHashMap<ConnectionIdHolder, LinkRequest>()

    // The policy the connections follow; null until known. Written while holding the mutex.
    private val activePolicy = MutableStateFlow<TransportPolicy?>(null)

    override val anyChannelConnected: Flow<Boolean> = combine(
        activePolicy,
        combine(connectors.map { (transport, connector) -> connector.anyChannelConnected.map { transport to it } }) { it.toMap() }
    ) { policy, isConnectedByTransport ->
        isConnectedByTransport.any { (transport, isConnected) -> isConnected && policy?.mayUse(transport) != false }
    }.distinctUntilChanged()

    override val peerConnectionStatus: Flow<Map<String, PeerConnectionStatus>> = combine(
        activePolicy,
        combine(connectors.map { (transport, connector) -> connector.peerConnectionStatus.map { transport to it } }) { it.toMap() }
    ) { policy, statusesByTransport ->
        // Only the transports the policy gives each link: a transport being switched off is not reported anymore.
        mergeStatuses(
            statusesByTransport.map { (transport, statuses) ->
                if (policy == null) {
                    statuses
                } else {
                    statuses.filterKeys { connectorId -> transport in policy.transportsFor(ConnectionIdHolder(connectorId)) }
                }
            }
        )
    }.distinctUntilChanged()

    override val dataChannelMessagesFromRemoteClients: SharedFlow<DataChannelWrapperEvent> = connectors.values
        .map { connector -> connector.dataChannelMessagesFromRemoteClients }
        .merge()
        .shareIn(scope = applicationScope, started = SharingStarted.WhileSubscribed())

    init {
        applicationScope.launch(ioDispatcher) {
            combine(settings.transport, settings.irohCapableConnectionIds) { mode, irohCapableConnectionIds ->
                TransportPolicy(mode = mode, irohCapableConnectionIds = irohCapableConnectionIds)
            }
                .distinctUntilChanged()
                .collect { policy -> applyPolicy(policy) }
        }
        connectors[PeerdroidTransport.IROH]?.let { irohConnector ->
            applicationScope.launch(ioDispatcher) { learnIrohSupport(irohConnector) }
        }
    }

    override suspend fun connectToConnectorExtension(
        p2pTransportProfile: P2pTransportProfile,
        encryptionKey: RadixConnectPassword
    ): Result<Unit> {
        val connectionId = ConnectionIdHolder(encryptionKey)
        val request = LinkRequest(p2pTransportProfile = p2pTransportProfile, password = encryptionKey)
        val policy = mutex.withLock {
            requestedLinks[connectionId] = request
            resolvePolicy()
        }
        return connectStillWanted(transports = policy.transportsFor(connectionId), connectionId = connectionId, request = request)
    }

    override suspend fun deleteConnector(connectionId: ConnectionIdHolder) {
        mutex.withLock { requestedLinks.remove(connectionId) }
        // All of them, whatever the policy: removes anything left over from a previous policy too.
        connectors.values.forEach { connector -> connector.deleteConnector(connectionId) }
        runCatchingCancellable { settings.forgetLink(connectionId) }
            .onFailure { error -> Timber.w("⚙️ failed to forget link ${connectionId.id}: ${error.javaClass.simpleName}") }
    }

    override fun terminateConnectionToConnectorExtension() {
        // Synchronously, like the transports do, so that links connected right after this call are kept.
        requestedLinks.clear()
        connectors.values.forEach { connector -> connector.terminateConnectionToConnectorExtension() }
    }

    override suspend fun sendDataChannelMessageToRemoteClient(remoteConnectorId: String, message: String): Result<Unit> {
        val transports = currentPolicy().transportsFor(ConnectionIdHolder(remoteConnectorId))
        return sendOnce(connectorId = remoteConnectorId, transports = transports, message = message)
    }

    override suspend fun sendDataChannelMessageToAllRemoteClients(message: String): Result<Unit> {
        val policy = currentPolicy()
        val connectedConnectorIds = connectors.flatMap { (transport, connector) ->
            connector.peerConnectionStatus.first()
                .filter { (connectorId, status) ->
                    status == PeerConnectionStatus.OPEN && transport in policy.transportsFor(ConnectionIdHolder(connectorId))
                }
                .keys
        }.toSet()
        if (connectedConnectorIds.isEmpty()) {
            Timber.e("📯 failed to send message to all remote clients: none is connected❗")
            return Result.failure(MessageNotSentException("no connector is connected"))
        }

        val results = coroutineScope {
            connectedConnectorIds.map { connectorId ->
                async { sendOnce(connectorId, policy.transportsFor(ConnectionIdHolder(connectorId)), message) }
            }.awaitAll()
        }
        return results.firstOrNull { it.isSuccess } ?: run {
            Timber.e("📯 failed to send message to all remote clients❗")
            // A failure that may have delivered the message wins over "not sent", so nobody sends it again.
            results.firstOrNull { it.exceptionOrNull() !is MessageNotSentException } ?: results.first()
        }
    }

    override suspend fun linkDiagnostics(): List<LinkDiagnostics> {
        val policy = currentPolicy()
        val statuses = peerConnectionStatus.first()
        return requestedLinks.keys
            .sortedBy { it.id }
            .map { connectionId ->
                LinkDiagnostics(
                    connectionId = connectionId.id,
                    status = statuses[connectionId.id],
                    transports = policy.transportsFor(connectionId)
                        .sortedBy { it.ordinal }
                        .mapNotNull { transport -> connectors[transport]?.diagnostics(connectionId) }
                )
            }
    }

    // Sends [message] once to [connectorId]: over its connected transports first, in preference order, moving on to
    // the next transport only while nothing was sent.
    private suspend fun sendOnce(connectorId: String, transports: Set<PeerdroidTransport>, message: String): Result<Unit> {
        val orderedTransports = if (transports.size > 1) {
            val connectedTransports = transports.filter { transport ->
                connectors[transport]?.peerConnectionStatus?.first()?.get(connectorId) == PeerConnectionStatus.OPEN
            }
            transports.sortedWith(compareBy<PeerdroidTransport> { it !in connectedTransports }.thenBy { it.ordinal })
        } else {
            transports.toList()
        }

        var result: Result<Unit> = Result.failure(MessageNotSentException("no transport for connector $connectorId"))
        for (connector in orderedTransports.mapNotNull { connectors[it] }) {
            result = connector.sendDataChannelMessageToRemoteClient(connectorId, message)
            if (result.exceptionOrNull() !is MessageNotSentException) break
        }
        return result
    }

    // Called for one policy change at a time (the settings are collected sequentially).
    private suspend fun applyPolicy(policy: TransportPolicy) {
        val (previous, links) = mutex.withLock {
            val previous = activePolicy.value
            activePolicy.value = policy
            previous to requestedLinks.toMap()
        }
        // Nothing was connected before the policy was known: connectToConnectorExtension resolves it first.
        if (previous == null || previous == policy) return

        Timber.d("⚙️ Radix Connect transport policy changed, mode: ${policy.mode}")
        links.forEach { (connectionId, request) ->
            val previousTransports = previous.transportsFor(connectionId)
            val transports = policy.transportsFor(connectionId)
            // Awaited, link by link (a terminate would finish asynchronously), so that a transport enabled again
            // right after starts from a clean state.
            (previousTransports - transports).forEach { transport -> connectors[transport]?.deleteConnector(connectionId) }
            val addedTransports = transports - previousTransports
            if (addedTransports.isNotEmpty()) {
                connectStillWanted(addedTransports, connectionId, request)
            }
        }
    }

    // Connects without holding the mutex, then undoes it on the transports that are no longer wanted because the
    // link was deleted (or terminated), or the policy changed, in the meantime.
    private suspend fun connectStillWanted(
        transports: Set<PeerdroidTransport>,
        connectionId: ConnectionIdHolder,
        request: LinkRequest
    ): Result<Unit> {
        val result = connect(transports, request)
        val isRequested = requestedLinks.containsKey(connectionId)
        val wantedTransports = activePolicy.value?.transportsFor(connectionId)
        transports
            .filter { transport -> !isRequested || (wantedTransports != null && transport !in wantedTransports) }
            .forEach { transport -> connectors[transport]?.deleteConnector(connectionId) }
        return result
    }

    // Succeeds if any of the transports connected.
    private suspend fun connect(transports: Set<PeerdroidTransport>, request: LinkRequest): Result<Unit> {
        val targets = transports.mapNotNull { connectors[it] }
        val results = when (targets.size) {
            0 -> listOf(Result.failure(IllegalStateException("no transport is available for this link")))
            1 -> listOf(targets.single().connectToConnectorExtension(request.p2pTransportProfile, request.password))
            else -> coroutineScope {
                targets.map { connector ->
                    async { connector.connectToConnectorExtension(request.p2pTransportProfile, request.password) }
                }.awaitAll()
            }
        }
        return results.firstOrNull { it.isSuccess } ?: results.first()
    }

    // A link whose iroh session connects supports iroh, whatever the mode.
    private suspend fun learnIrohSupport(irohConnector: PeerdroidConnector) {
        irohConnector.peerConnectionStatus.collect { statuses ->
            statuses
                .filter { (connectorId, status) ->
                    status == PeerConnectionStatus.OPEN &&
                        activePolicy.value?.irohCapableConnectionIds?.contains(connectorId) != true
                }
                .keys
                .forEach { connectorId ->
                    runCatchingCancellable { settings.rememberIrohSupport(ConnectionIdHolder(connectorId)) }
                        .onFailure { error -> Timber.w("⚙️ failed to remember iroh support: ${error.javaClass.simpleName}") }
                }
        }
    }

    // Requires the mutex.
    private suspend fun resolvePolicy(): TransportPolicy = activePolicy.value
        ?: readPolicy().also { policy -> activePolicy.value = policy }

    private suspend fun currentPolicy(): TransportPolicy = activePolicy.value ?: readPolicy()

    private suspend fun readPolicy() = TransportPolicy(
        mode = settings.transport.first(),
        irohCapableConnectionIds = settings.irohCapableConnectionIds.first()
    )

    companion object {

        internal fun mergeStatuses(statuses: List<Map<String, PeerConnectionStatus>>): Map<String, PeerConnectionStatus> =
            statuses.flatMap { it.keys }.toSet().associateWith { connectorId ->
                val connectorStatuses = statuses.mapNotNull { it[connectorId] }
                when {
                    PeerConnectionStatus.OPEN in connectorStatuses -> PeerConnectionStatus.OPEN
                    PeerConnectionStatus.CONNECTING in connectorStatuses -> PeerConnectionStatus.CONNECTING
                    else -> PeerConnectionStatus.CLOSED
                }
            }
    }
}
