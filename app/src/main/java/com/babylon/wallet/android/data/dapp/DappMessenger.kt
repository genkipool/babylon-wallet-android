@file:Suppress("LongParameterList")

package com.babylon.wallet.android.data.dapp

import com.radixdlt.sargon.WalletToDappInteractionResponse
import com.radixdlt.sargon.extensions.toJson
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

/**
 * The main responsibility of this class is to
 * - build the (dapp) responses
 * - to send responses to dapp
 *
 */
interface DappMessenger {

    suspend fun sendWalletInteractionResponseFailure(
        remoteConnectorId: String,
        payload: String
    ): Result<Unit>

    suspend fun sendTransactionWriteResponseSuccess(
        remoteConnectorId: String,
        payload: String
    ): Result<Unit>

    suspend fun sendWalletInteractionSuccessResponse(
        remoteConnectorId: String,
        response: WalletToDappInteractionResponse
    ): Result<Unit>
}

class DappMessengerImpl @Inject constructor(
    private val peerdroidClient: PeerdroidClient
) : DappMessenger {

    override suspend fun sendTransactionWriteResponseSuccess(
        remoteConnectorId: String,
        payload: String
    ): Result<Unit> = send(remoteConnectorId, payload)

    override suspend fun sendWalletInteractionResponseFailure(
        remoteConnectorId: String,
        payload: String
    ): Result<Unit> = send(remoteConnectorId, payload)

    override suspend fun sendWalletInteractionSuccessResponse(
        remoteConnectorId: String,
        response: WalletToDappInteractionResponse
    ): Result<Unit> {
        val messageJson = try {
            response.toJson()
        } catch (e: Exception) {
            Timber.d(e)
            ""
        }
        return send(remoteConnectorId, messageJson)
    }

    /**
     * Once the person decided, the answer goes out even if the screen that asked closes meanwhile
     * (it does as soon as they approve or reject). Over iroh a send waits for the connector to
     * confirm it, which takes a round trip: tied to the screen, it was cancelled half way, and the
     * connector never got the answer. Each transport bounds its own send.
     */
    private suspend fun send(remoteConnectorId: String, message: String): Result<Unit> =
        withContext(NonCancellable) {
            peerdroidClient.sendMessage(remoteConnectorId, message)
        }
}
