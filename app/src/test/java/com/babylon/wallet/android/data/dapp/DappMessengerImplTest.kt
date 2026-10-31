package com.babylon.wallet.android.data.dapp

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DappMessengerImplTest {

    private val sent = mutableListOf<String>()

    // As over iroh: the send returns once the connector confirmed it, a round trip later.
    private val peerdroidClient = mockk<PeerdroidClient> {
        coEvery { sendMessage(any<String>(), any<String>()) } coAnswers {
            delay(ROUND_TRIP_MS)
            sent += secondArg<String>()
            Result.success(Unit)
        }
    }

    private val sut = DappMessengerImpl(peerdroidClient)

    @Test
    fun `the answer goes out even when the screen that asked closes while it is being sent`() = runTest {
        val screen = launch {
            sut.sendWalletInteractionResponseFailure(remoteConnectorId = "connector", payload = "rejected")
        }
        runCurrent()

        // The person rejected: the request screen closes, and its work is cancelled.
        screen.cancel()
        advanceTimeBy(ROUND_TRIP_MS + 1)
        runCurrent()

        assertEquals(listOf("rejected"), sent)
    }

    private companion object {
        const val ROUND_TRIP_MS = 300L
    }
}
