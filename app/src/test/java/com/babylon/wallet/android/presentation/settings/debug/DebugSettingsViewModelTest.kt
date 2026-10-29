package com.babylon.wallet.android.presentation.settings.debug

import com.babylon.wallet.android.presentation.StateViewModelTest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.core.preferences.PreferencesManager

@OptIn(ExperimentalCoroutinesApi::class)
class DebugSettingsViewModelTest : StateViewModelTest<DebugSettingsViewModel>() {

    private val preferencesManager = mockk<PreferencesManager>()

    override fun initVM(): DebugSettingsViewModel = DebugSettingsViewModel(preferencesManager)

    @Before
    override fun setUp() {
        super.setUp()
        every { preferencesManager.isLinkConnectionStatusIndicatorEnabled } returns flowOf(false)
        every { preferencesManager.radixConnectTransport } returns flowOf(RadixConnectTransport.IROH)
        every { preferencesManager.irohRelayUrl } returns flowOf("https://relay.example.com")
        coEvery { preferencesManager.setRadixConnectTransport(any()) } returns Unit
    }

    @Test
    fun `the current Radix Connect settings are shown`() = runTest {
        val vm = vm.value
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.radixConnectState.collect {} }
        advanceUntilIdle()

        assertEquals(
            DebugSettingsViewModel.RadixConnect(
                transport = RadixConnectTransport.IROH,
                irohRelayUrl = "https://relay.example.com"
            ),
            vm.radixConnectState.value
        )
    }

    @Test
    fun `the selected transport is stored`() = runTest {
        val vm = vm.value

        vm.onRadixConnectTransportSelected(RadixConnectTransport.WEBRTC_AND_IROH)
        advanceUntilIdle()

        coVerify(exactly = 1) { preferencesManager.setRadixConnectTransport(RadixConnectTransport.WEBRTC_AND_IROH) }
    }
}
