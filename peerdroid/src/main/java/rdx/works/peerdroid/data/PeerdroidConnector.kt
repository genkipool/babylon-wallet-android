@file:Suppress("TooManyFunctions")

package rdx.works.peerdroid.data

import android.content.Context
import com.radixdlt.sargon.P2pTransportProfile
import com.radixdlt.sargon.RadixConnectPassword
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import rdx.works.peerdroid.data.webrtc.DataChannelReaders
import rdx.works.peerdroid.data.webrtc.WebRtcManager
import rdx.works.peerdroid.data.webrtc.model.PeerConnectionEvent
import rdx.works.peerdroid.data.webrtc.model.SessionDescriptionWrapper
import rdx.works.peerdroid.data.webrtc.wrappers.datachannel.DataChannelWrapper
import rdx.works.peerdroid.data.websocket.WebSocketClient
import rdx.works.peerdroid.data.websocket.model.RpcMessage.AnswerPayload.Companion.toAnswerPayload
import rdx.works.peerdroid.data.websocket.model.SignalingServerMessage.Confirmation
import rdx.works.peerdroid.data.websocket.model.SignalingServerMessage.Error
import rdx.works.peerdroid.data.websocket.model.SignalingServerMessage.RemoteData
import rdx.works.peerdroid.data.websocket.model.SignalingServerMessage.RemoteInfo
import rdx.works.peerdroid.di.ApplicationScope
import rdx.works.peerdroid.di.IoDispatcher
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.DataChannelHolder
import rdx.works.peerdroid.domain.DataChannelWrapperEvent
import rdx.works.peerdroid.domain.LinkEvent
import rdx.works.peerdroid.domain.MessageNotSentException
import rdx.works.peerdroid.domain.PeerConnectionHolder
import rdx.works.peerdroid.domain.PeerConnectionStatus
import rdx.works.peerdroid.domain.RemoteClientHolder
import rdx.works.peerdroid.domain.TransportDiagnostics
import rdx.works.peerdroid.domain.WebSocketHolder
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

interface PeerdroidConnector {

    val anyChannelConnected: Flow<Boolean>

    val peerConnectionStatus: Flow<Map<String, PeerConnectionStatus>>

    suspend fun connectToConnectorExtension(
        p2pTransportProfile: P2pTransportProfile,
        encryptionKey: RadixConnectPassword
    ): Result<Unit>

    suspend fun deleteConnector(connectionId: ConnectionIdHolder)

    fun terminateConnectionToConnectorExtension()

    val dataChannelMessagesFromRemoteClients: SharedFlow<DataChannelWrapperEvent>

    suspend fun sendDataChannelMessageToRemoteClient(remoteConnectorId: String, message: String): Result<Unit>

    suspend fun sendDataChannelMessageToAllRemoteClients(message: String): Result<Unit>

    /**
     * A connectivity snapshot of the link [connectionId] on this transport (no secrets), or null when the transport
     * does not provide one.
     */
    fun diagnostics(connectionId: ConnectionIdHolder): TransportDiagnostics? = null

    /**
     * The last few things that happened to the link [connectionId] on this transport (no secrets), oldest first.
     */
    fun recentEvents(connectionId: ConnectionIdHolder): List<LinkEvent> = emptyList()

    /**
     * The app came back to the foreground. Its connections may have died while the process was frozen, unnoticed
     * until a timeout: a transport that can check them quickly does so now. Returns at once.
     */
    fun onAppForeground() = Unit

    /**
     * The app went to the background, where requests cannot be approved: a transport may stop what costs battery
     * there until [onAppForeground]. Returns at once.
     */
    fun onAppBackground() = Unit
}

internal class PeerdroidConnectorImpl(
    @ApplicationContext private val applicationContext: Context,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : PeerdroidConnector {

    // one per connection id (= link connection). One CE can host multiple remote clients (dApps)
    private val mapOfWebSockets = ConcurrentHashMap<ConnectionIdHolder, WebSocketHolder>()

    // TODO change key of the map to ConnectionIdHolder and remove the ConnectionIdHolder from the PeerConnectionHolder
    // one per remote client (dApp)
    private val mapOfPeerConnections = ConcurrentHashMap<RemoteClientHolder, PeerConnectionHolder>()

    // TODO remove the ConnectionIdHolder from the DataChannelHolder
    // One per CE:
    // One DataChannel for each CE (browser) and CE will forward the messages to the right client (dApp) based on the request id.
    private val mapOfDataChannels = ConcurrentHashMap<ConnectionIdHolder, DataChannelHolder>()

    // The requests the app took from each link and has not answered, told to its connector on every channel.
    private val held = HeldRequests()

    // Every open data channel's reader, all handing their messages to dataChannelMessagesFromRemoteClients.
    private val readers = DataChannelReaders(applicationScope + ioDispatcher)

    private val isAnyChannelConnected = MutableStateFlow(false)

    private val _peerConnectionStatus = MutableStateFlow(emptyMap<String, PeerConnectionStatus>())

    // The last failure of each link, for the diagnostics.
    private val lastErrors = ConcurrentHashMap<ConnectionIdHolder, String>()

    private val logThrottle = LogThrottle()

    private val events = LinkEventLog()

    init {
        Timber.d("⚙️ init PeerdroidConnector")
    }

    override val anyChannelConnected: Flow<Boolean>
        get() = isAnyChannelConnected.asSharedFlow()

    override val peerConnectionStatus: Flow<Map<String, PeerConnectionStatus>>
        get() = _peerConnectionStatus

    override suspend fun connectToConnectorExtension(
        p2pTransportProfile: P2pTransportProfile,
        encryptionKey: RadixConnectPassword
    ): Result<Unit> {
        val connectionId = ConnectionIdHolder(encryptionKey)

        return withContext(ioDispatcher) {
            if (mapOfWebSockets.containsKey(connectionId) &&
                p2pTransportProfile == mapOfWebSockets[connectionId]?.p2pTransportProfile
            ) {
                RadixConnectLog.d("⚙️ ${connectionId.logId} webrtc already started: kept")
                return@withContext Result.success(Unit)
            }

            val startedAt = System.currentTimeMillis()
            RadixConnectLog.i("⚙️ ${connectionId.logId} webrtc starting: signaling server ${p2pTransportProfile.signalingServer}")
            val webSocketClient = WebSocketClient(applicationContext)
            webSocketClient.initSession(
                connectionId = connectionId,
                encryptionKey = encryptionKey,
                signalingServerUrl = p2pTransportProfile.signalingServer
            ).onSuccess {
                val job = listenForMessagesFromRemoteClients(p2pTransportProfile, connectionId, webSocketClient)
                mapOfWebSockets[connectionId] = WebSocketHolder(
                    webSocketClient = webSocketClient,
                    listenMessagesJob = job,
                    p2pTransportProfile = p2pTransportProfile
                )
                val elapsedMs = System.currentTimeMillis() - startedAt
                RadixConnectLog.i("⚙️ ${connectionId.logId} webrtc started: signaling server connected in $elapsedMs ms")
                events.record(connectionId, SOURCE, "started: signaling server connected")
            }.onFailure { error ->
                recordFailure(connectionId, "could not connect to the signaling server: ${error.describe()}")
            }
        }
    }

    override suspend fun deleteConnector(connectionId: ConnectionIdHolder) {
        if (mapOfWebSockets.containsKey(connectionId)) {
            RadixConnectLog.i("⚙️ ${connectionId.logId} webrtc stopping: the link is deleted or no longer uses webrtc")
            events.record(connectionId, SOURCE, "stopped")
        }
        lastErrors.remove(connectionId)
        logThrottle.forget(connectionId.id)
        withContext(ioDispatcher) {
            val webSocketHolder = mapOfWebSockets.remove(connectionId)
            webSocketHolder?.let {
                webSocketHolder.listenMessagesJob.cancel()
                webSocketHolder.webSocketClient.closeSession()
            }
            // close and remove data channels for this connection id
            val dataChannelsForTermination = mapOfDataChannels.values.filter { dataChannelHolder ->
                dataChannelHolder.connectionIdHolder == connectionId
            }
            dataChannelsForTermination.forEach { dataChannelHolder ->
                dataChannelHolder.dataChannel.close()
            }
            // close and remove the peer connections, their jobs and their readers for this connection id
            val peerConnectionsForTermination = mapOfPeerConnections.filterValues { peerConnectionHolder ->
                peerConnectionHolder.connectionIdHolder == connectionId
            }
            peerConnectionsForTermination.forEach { (remoteClientHolder, peerConnectionHolder) ->
                readers.stop(remoteClientHolder)
                peerConnectionHolder.observePeerConnectionJob.cancel()
                peerConnectionHolder.webRtcManager.close()
            }
            mapOfPeerConnections.keys.removeAll(peerConnectionsForTermination.keys)
            mapOfDataChannels.values.removeAll(dataChannelsForTermination.toSet())
            updatePeerConnectionStatus(connectionId = connectionId, isOpen = false, isDeleted = true)
            RadixConnectLog.d("⚙️ ${connectionId.logId} webrtc stopped")
        }
    }

    override fun terminateConnectionToConnectorExtension() {
        applicationScope.launch(ioDispatcher) {
            RadixConnectLog.i("⚙️ webrtc terminating every connection (${mapOfWebSockets.size} links)")
            mapOfWebSockets.keys.forEach { connectionId -> events.record(connectionId, SOURCE, "stopped: all connections terminated") }
            mapOfWebSockets.values.forEach { webSocketHolder ->
                webSocketHolder.listenMessagesJob.cancel()
                webSocketHolder.webSocketClient.closeSession()
            }
            mapOfWebSockets.clear()

            readers.stopAll()
            mapOfDataChannels.values.forEach { dataChannelHolder ->
                dataChannelHolder.dataChannel.close()
            }
            mapOfDataChannels.clear()

            mapOfPeerConnections.values.forEach { peerConnectionHolder ->
                peerConnectionHolder.observePeerConnectionJob.cancel()
                peerConnectionHolder.webRtcManager.close()
            }
            mapOfPeerConnections.clear()
            _peerConnectionStatus.tryEmit(emptyMap())
            Timber.d("⚙️ \uD83D\uDEAB all link connection terminated and cleared ✅")
        }
    }

    // The incoming messages of every open data channel, in one flow (see DataChannelReaders).
    override val dataChannelMessagesFromRemoteClients: SharedFlow<DataChannelWrapperEvent> = readers.messages

    override fun recentEvents(connectionId: ConnectionIdHolder): List<LinkEvent> = events.recent(connectionId)

    override fun diagnostics(connectionId: ConnectionIdHolder): TransportDiagnostics.WebRtc = TransportDiagnostics.WebRtc(
        status = _peerConnectionStatus.value[connectionId.id],
        lastError = lastErrors[connectionId],
        signalingServer = mapOfWebSockets[connectionId]?.p2pTransportProfile?.signalingServer
    )

    override suspend fun sendDataChannelMessageToRemoteClient(
        remoteConnectorId: String,
        message: String
    ): Result<Unit> {
        return withContext(ioDispatcher) {
            val connectionIdHolder = ConnectionIdHolder(id = remoteConnectorId)
            if (mapOfDataChannels.contains(key = connectionIdHolder)) {
                val result = mapOfDataChannels[connectionIdHolder]
                    ?.dataChannel
                    ?.sendMessage(message)
                    ?: Result.failure(MessageNotSentException("failed to send message to CE because data channel doesn't exist"))
                result.onSuccess { held.sent(connectionIdHolder, message) }
                result.onFailure { error ->
                    // The size only: never the contents.
                    recordFailure(connectionIdHolder, "failed to send a message (${message.length} chars): ${error.describe()}")
                }
            } else {
                recordFailure(connectionIdHolder, "failed to send a message (${message.length} chars): no open data channel")
                Result.failure(MessageNotSentException("failed to send message to CE"))
            }
        }
    }

    // Whether the app is in the background, as the connectors are told over each data channel (a `walletPresence`
    // message): the extension's pending request cards say so. A connector that does not know it ignores it, as it
    // carries no interaction id.
    @Volatile
    private var appInBackground = false

    override fun onAppBackground() = tellPresence(inBackground = true)

    override fun onAppForeground() = tellPresence(inBackground = false)

    private fun tellPresence(inBackground: Boolean) {
        appInBackground = inBackground
        if (mapOfDataChannels.isEmpty()) return
        applicationScope.launch(ioDispatcher) {
            val message = walletPresenceMessage(inBackground)
            mapOfDataChannels.values.forEach { channel -> channel.dataChannel.sendMessage(message) }
        }
    }

    override suspend fun sendDataChannelMessageToAllRemoteClients(message: String): Result<Unit> {
        return withContext(ioDispatcher) {
            val jobs = mapOfDataChannels.values.map { channel ->
                async { channel.dataChannel.sendMessage(message) }
            }
            val results = jobs.awaitAll()
            if (results.any { it.isSuccess }) {
                Result.success(Unit)
            } else {
                Timber.e("📯 failed to send message to all remote clients❗")
                Result.failure(Throwable("failed to send message to all remote clients"))
            }
        }
    }

    private fun listenForMessagesFromRemoteClients(
        p2pTransportProfile: P2pTransportProfile,
        connectionId: ConnectionIdHolder,
        webSocketClient: WebSocketClient
    ): Job {
        val job = applicationScope.launch(ioDispatcher) {
            webSocketClient
                .listenForMessages()
                .collect { signalingServerMessage ->
                    when (signalingServerMessage) {
                        is RemoteInfo -> {
                            if (signalingServerMessage is RemoteInfo.ClientConnected) {
                                Timber.d(
                                    "⚙️ \uD83D\uDCE1️ remote client connected with remoteClientId: " +
                                        "${signalingServerMessage.remoteClientId} ⬇️ \uD83D\uDFE9"
                                )
                                val peerConnectionReadyForNegotiationDeferred = CompletableDeferred<Unit>()
                                val remoteClientHolder = RemoteClientHolder(id = signalingServerMessage.remoteClientId)
                                val peerConnectionHolder = createAndObservePeerConnectionForRemoteClient(
                                    p2pTransportProfile = p2pTransportProfile,
                                    remoteClientHolder = remoteClientHolder,
                                    connectionId = connectionId,
                                    renegotiationDeferred = peerConnectionReadyForNegotiationDeferred
                                )
                                peerConnectionReadyForNegotiationDeferred.await()
                                mapOfPeerConnections[remoteClientHolder] = peerConnectionHolder
                                Timber.d("⚙️ ℹ️ current count of peer connections: ${mapOfPeerConnections.size}")
                            }
                        }

                        is RemoteData -> {
                            if (signalingServerMessage is RemoteData.Offer) {
                                val remoteClientHolder = RemoteClientHolder(id = signalingServerMessage.remoteClientId)
                                Timber.d("⚙️ \uD83D\uDCE1 offer received from remote client: $remoteClientHolder ⬇️")
                                val isSuccess = processOfferFromRemoteClientAndSendAnswer(
                                    offer = signalingServerMessage,
                                    connectionId = connectionId,
                                    remoteClientHolder = remoteClientHolder
                                )
                                if (isSuccess.not()) {
                                    recordFailure(connectionId, "could not answer the offer of the connector extension")
                                    terminatePeerConnectionAndDataChannel(remoteClientHolder, connectionId)
                                    return@collect
                                }
                            }
                            if (signalingServerMessage is RemoteData.IceCandidate) {
                                Timber.d(
                                    "⚙️ \uD83D\uDCE1 ice candidate received from remote client: ${signalingServerMessage.remoteClientId} ⬇️"
                                )
                                addRemoteIceCandidateInWebRtc(signalingServerMessage)
                            }
                        }

                        is Confirmation -> {}
                        is Error -> {
                            recordFailure(connectionId, "signaling server error: ${signalingServerMessage.javaClass.simpleName}")
                        }
                    }
                }
        }
        return job
    }

    @Suppress("LongMethod")
    private fun createAndObservePeerConnectionForRemoteClient(
        p2pTransportProfile: P2pTransportProfile,
        remoteClientHolder: RemoteClientHolder,
        connectionId: ConnectionIdHolder,
        renegotiationDeferred: CompletableDeferred<Unit>
    ): PeerConnectionHolder {
        val webRtcManager = WebRtcManager(applicationContext, p2pTransportProfile)
        val job = webRtcManager.createPeerConnection(remoteClientId = remoteClientHolder.id)
            .onStart { // for debugging
                Timber.d("⚙️ ⚡ start observing webrtc events for remote client: $remoteClientHolder")
            }
            .onCompletion { // for debugging
                Timber.d("⚙️ ⚡ end observing webrtc events for remote client: $remoteClientHolder")
            }
            .onEach { event ->
                when (event) {
                    is PeerConnectionEvent.RenegotiationNeeded -> {
                        updatePeerConnectionStatus(connectionId = connectionId, isConnecting = true)
                        Timber.d("⚙️ ⚡ renegotiation needed for remote client: $remoteClientHolder \uD83C\uDD97")
                        renegotiationDeferred.complete(Unit)
                    }

                    is PeerConnectionEvent.IceGatheringChange -> {
                        Timber.d("⚙️ ⚡ ice gathering state changed: ${event.state} for remote client: $remoteClientHolder")
                    }

                    is PeerConnectionEvent.IceCandidate -> {
                        Timber.d("⚙️ ⚡ ice candidate generated for remote client: $remoteClientHolder")
                        sendIceCandidateToRemoteClient(connectionId, remoteClientHolder, event.data)
                    }

                    is PeerConnectionEvent.SignalingState -> {
                        Timber.d("⚙️ ⚡ signaling state changed: ${event.message} for remote client: $remoteClientHolder")
                    }

                    is PeerConnectionEvent.Connected -> {
                        Timber.d("⚙️ ⚡ peer connection connected for remote client: $remoteClientHolder \uD83D\uDFE2")
                        val dataChannel = DataChannelWrapper(
                            connectionIdHolder = connectionId,
                            webRtcDataChannel = webRtcManager.getDataChannel()
                        )
                        readers.start(
                            remoteClient = remoteClientHolder,
                            events = dataChannel.dataChannelEvents.onEach { dataChannelEvent ->
                                if (dataChannelEvent is DataChannelWrapperEvent.Error) {
                                    recordFailure(connectionId, "data channel error (invalid or unverified message)")
                                }
                                if (dataChannelEvent is DataChannelWrapperEvent.MessageFromRemoteConnectionId) {
                                    held.took(connectionId, dataChannelEvent.messageInJsonString)
                                }
                            }
                        )
                        mapOfDataChannels[connectionId] = DataChannelHolder(
                            connectionIdHolder = connectionId,
                            remoteClientHolder = remoteClientHolder,
                            dataChannel = dataChannel
                        )
                        isAnyChannelConnected.tryEmit(mapOfDataChannels.values.isNotEmpty())
                        updatePeerConnectionStatus(connectionId = connectionId, isConnecting = false, isOpen = true)
                        Timber.d("⚙️ ℹ️ current count of data channels: ${mapOfDataChannels.size}")
                        // Once the channel can carry them: which of its requests the app still has (a connector
                        // sends again one the app lost with its process), and whether it is in the background.
                        applicationScope.launch(ioDispatcher) {
                            delay(PRESENCE_ON_NEW_CHANNEL_DELAY_MS)
                            dataChannel.sendMessage(held.inventoryMessage(connectionId))
                            if (appInBackground) dataChannel.sendMessage(walletPresenceMessage(inBackground = true))
                        }
                    }

                    is PeerConnectionEvent.Disconnected -> {
                        recordFailure(connectionId, "peer connection disconnected")
                        terminatePeerConnectionAndDataChannel(remoteClientHolder, connectionId)
                        isAnyChannelConnected.tryEmit(mapOfDataChannels.values.isNotEmpty())
                        updatePeerConnectionStatus(connectionId = connectionId, isConnecting = false, isOpen = false)
                    }

                    is PeerConnectionEvent.Failed -> {
                        recordFailure(connectionId, "peer connection failed")
                        terminatePeerConnectionAndDataChannel(remoteClientHolder, connectionId)
                    }
                }
            }
            .catch { exception ->
                recordFailure(connectionId, "peer connection error: ${exception.describe()}")
                terminatePeerConnectionAndDataChannel(remoteClientHolder, connectionId)
            }
            .cancellable()
            .flowOn(ioDispatcher)
            .launchIn(applicationScope)

        return PeerConnectionHolder(
            connectionIdHolder = connectionId,
            webRtcManager = webRtcManager,
            observePeerConnectionJob = job
        )
    }

    private fun terminatePeerConnectionAndDataChannel(
        remoteClientHolder: RemoteClientHolder,
        connectionId: ConnectionIdHolder
    ) {
        Timber.d("⚙️ \uD83D\uDEAB terminating link connection for remote client: $remoteClientHolder")
        readers.stop(remoteClientHolder)
        // The link's data channel, only if it is this connection's: a connection that went away after the link's
        // next one opened must not take the next one's channel with it (its own closes with its peer connection).
        val dataChannelHolder = mapOfDataChannels[connectionId]?.takeIf { it.remoteClientHolder == remoteClientHolder }
        dataChannelHolder?.let {
            mapOfDataChannels.remove(connectionId, dataChannelHolder)
            dataChannelHolder.dataChannel.close()
        }
        val peerConnectionHolder = mapOfPeerConnections.remove(remoteClientHolder)
        peerConnectionHolder?.let {
            peerConnectionHolder.observePeerConnectionJob.cancel()
            peerConnectionHolder.webRtcManager.close()
        }
        Timber.d("⚙️ \uD83D\uDEAB link connection terminated for remote client: $remoteClientHolder ✅")
    }

    private suspend fun processOfferFromRemoteClientAndSendAnswer(
        offer: RemoteData.Offer,
        connectionId: ConnectionIdHolder,
        remoteClientHolder: RemoteClientHolder
    ): Boolean {
        suspend fun setRemoteDescriptionFromOffer(offer: RemoteData.Offer): Boolean {
            val sessionDescription = SessionDescriptionWrapper(
                type = SessionDescriptionWrapper.Type.OFFER,
                sessionDescriptionValue = SessionDescriptionWrapper.SessionDescriptionValue(offer.sdp)
            )
            val webRtcManager = mapOfPeerConnections[remoteClientHolder]?.webRtcManager ?: return false
            return webRtcManager.setRemoteDescription(sessionDescription)
                .onFailure {
                    Timber.e(
                        "⚙️ ⚡ failed to set remote description:${it.message} for remote client: $remoteClientHolder❗"
                    )
                }
                .isSuccess
        }

        @Suppress("ReturnCount")
        suspend fun createAndSendAnswerToRemoteClient(
            connectionIdHolder: ConnectionIdHolder,
            remoteClientHolder: RemoteClientHolder
        ): Boolean {
            val webRtcManager = mapOfPeerConnections[remoteClientHolder]?.webRtcManager ?: return false
            val result = webRtcManager.createAnswer()

            result.getOrNull()?.let { sessionDescriptionValue ->
                val localSessionDescription = SessionDescriptionWrapper(
                    type = SessionDescriptionWrapper.Type.ANSWER,
                    sessionDescriptionValue = sessionDescriptionValue
                )
                // first set the local session description
                val isSet = setLocalDescription(
                    remoteClientHolder = remoteClientHolder,
                    localSessionDescription = localSessionDescription
                )
                return if (isSet) {
                    // then send the answer to the remote client via signaling server
                    val webSocketClient = mapOfWebSockets[connectionIdHolder]?.webSocketClient ?: return false
//                    Timber.d("⚙️ \uD83D\uDCE1️ send answer to the remote client: $remoteClientHolder ⬆️")
                    webSocketClient.sendAnswerMessage(
                        remoteClientId = remoteClientHolder.id,
                        answerPayload = sessionDescriptionValue.toAnswerPayload()
                    )
                    true
                } else {
                    false
                }
            } ?: kotlin.run {
                Timber.e("⚙️ ⚡ failed to create answer: ${result.exceptionOrNull()?.message}❗")
                return false
            }
        }

        // set remote description of remote client to the wallet's WebRTC
        val remoteDescriptionResult = setRemoteDescriptionFromOffer(offer)
        // create answer with the local description and send it to remote client
        val answerToRemoteClientResult = createAndSendAnswerToRemoteClient(connectionId, remoteClientHolder)
        // both must succeed
        return remoteDescriptionResult && answerToRemoteClientResult
    }

    private suspend fun setLocalDescription(
        remoteClientHolder: RemoteClientHolder,
        localSessionDescription: SessionDescriptionWrapper
    ): Boolean {
        val webRtcManager = mapOfPeerConnections[remoteClientHolder]?.webRtcManager ?: return false
        return webRtcManager.setLocalDescription(localSessionDescription)
            .onFailure {
                Timber.e("⚙️ ⚡ failed to set local description:${it.message} for remote client: $remoteClientHolder❗")
            }
            .isSuccess
    }

    private suspend fun addRemoteIceCandidateInWebRtc(iceCandidate: RemoteData.IceCandidate) {
        val remoteIceCandidate = iceCandidate.remoteIceCandidate
        val remoteClientHolder = RemoteClientHolder(id = iceCandidate.remoteClientId)
        val webRtcManager = mapOfPeerConnections[remoteClientHolder]?.webRtcManager ?: return
        webRtcManager.addRemoteIceCandidate(remoteIceCandidate = remoteIceCandidate)
    }

    private fun sendIceCandidateToRemoteClient(
        connectionId: ConnectionIdHolder,
        remoteClientHolder: RemoteClientHolder,
        iceCandidateData: PeerConnectionEvent.IceCandidate.Data
    ) {
//        Timber.d("⚙️ \uD83D\uDCE1️ send ice candidate to the remote client: $remoteClientHolder ⬆️")
        applicationScope.launch(ioDispatcher) {
            val webSocketClient = mapOfWebSockets[connectionId]?.webSocketClient ?: return@launch
            webSocketClient.sendIceCandidateMessage(
                remoteClientId = remoteClientHolder.id,
                iceCandidateData = iceCandidateData
            )
        }
    }

    // Logged with the short connection id and the reason, collapsed when repeated, and kept for the diagnostics.
    private fun recordFailure(connectionId: ConnectionIdHolder, reason: String) {
        val redactedReason = reason.redactIpAddresses()
        lastErrors[connectionId] = redactedReason
        events.record(connectionId, SOURCE, redactedReason)
        logThrottle.log(connectionId.id, "⚙️ ${connectionId.logId} webrtc: $redactedReason") { line -> RadixConnectLog.w(line) }
    }

    private fun updatePeerConnectionStatus(
        connectionId: ConnectionIdHolder,
        isConnecting: Boolean = false,
        isOpen: Boolean = false,
        isDeleted: Boolean = false
    ) {
        val previousStatus = _peerConnectionStatus.value[connectionId.id]
        val mapOfPeerConnectionStatus = _peerConnectionStatus.value.toMutableMap()
        mapOfPeerConnectionStatus[connectionId.id] = if (isConnecting) {
            PeerConnectionStatus.CONNECTING
        } else {
            if (isOpen) {
                PeerConnectionStatus.OPEN
            } else {
                PeerConnectionStatus.CLOSED
            }
        }
        if (isDeleted) {
            mapOfPeerConnectionStatus.remove(connectionId.id)
        }
        _peerConnectionStatus.tryEmit(mapOfPeerConnectionStatus)
        val status = mapOfPeerConnectionStatus[connectionId.id]
        if (status != previousStatus) {
            val change = "${previousStatus.describe()} → ${status.describe()}"
            RadixConnectLog.i("⚙️ ${connectionId.logId} webrtc status: $change (data channels: ${mapOfDataChannels.size})")
            events.record(connectionId, SOURCE, change)
        }
    }

    private fun PeerConnectionStatus?.describe(): String = this?.name?.lowercase() ?: "not running"

    companion object {
        private const val SOURCE = "webrtc"
    }
}

/** Lets a channel just connected finish opening before it carries the presence. */
private const val PRESENCE_ON_NEW_CHANNEL_DELAY_MS = 500L

/** The message telling a connector whether the wallet's app is in the background. */
internal fun walletPresenceMessage(inBackground: Boolean): String =
    """{"discriminator":"walletPresence","inBackground":$inBackground}"""

