package com.babylon.wallet.android.fakes

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.core.preferences.PreferencesManager

/**
 * A [PreferencesManager] whose Radix Connect settings are kept in memory.
 */
class FakeRadixConnectPreferences {

    val transport = MutableStateFlow(RadixConnectTransport.DEFAULT)
    val irohRelayUrl = MutableStateFlow<String?>(null)

    val preferencesManager: PreferencesManager = mockk {
        every { radixConnectTransport } returns transport
        every { irohRelayUrl } returns this@FakeRadixConnectPreferences.irohRelayUrl
        coEvery { setRadixConnectTransport(any()) } answers { transport.value = firstArg() }
        coEvery { setIrohRelayUrl(any()) } answers {
            this@FakeRadixConnectPreferences.irohRelayUrl.value = firstArg<String?>()?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}
