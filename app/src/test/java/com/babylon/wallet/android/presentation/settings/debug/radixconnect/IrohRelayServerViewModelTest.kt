package com.babylon.wallet.android.presentation.settings.debug.radixconnect

import com.babylon.wallet.android.fakes.FakeRadixConnectPreferences
import com.babylon.wallet.android.presentation.StateViewModelTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rdx.works.peerdroid.data.iroh.IrohRelayConfig

@OptIn(ExperimentalCoroutinesApi::class)
class IrohRelayServerViewModelTest : StateViewModelTest<IrohRelayServerViewModel>() {

    private val preferencesManager = FakeRadixConnectPreferences().preferencesManager
    private var isLibraryAvailable = true

    private val irohRelayConfig = object : IrohRelayConfig {
        override fun defaultRelayUrl(): String {
            check(isLibraryAvailable) { "native library not loaded" }
            return DEFAULT_RELAY
        }

        override fun validateRelayUrl(relayUrl: String): String? = when {
            relayUrl.startsWith("https://") || relayUrl.startsWith("http://") -> null
            else -> "the scheme must be https or http"
        }
    }

    override fun initVM(): IrohRelayServerViewModel = IrohRelayServerViewModel(
        preferencesManager = preferencesManager,
        irohRelayConfig = irohRelayConfig,
        defaultDispatcher = coroutineRule.dispatcher
    )

    @Test
    fun `the default relay and the saved relay are shown`() = runTest {
        preferencesManager.setIrohRelayUrl("https://relay.example.com")

        val vm = vm.value
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(DEFAULT_RELAY, state.defaultRelayUrl)
        assertEquals("https://relay.example.com", state.relayUrl)
        assertFalse(state.isUsingDefaultRelay)
        assertFalse(state.isSaveEnabled)
    }

    @Test
    fun `an invalid relay URL shows why and cannot be saved`() = runTest {
        val vm = vm.value
        advanceUntilIdle()

        vm.onRelayUrlChanged("wss://relay.example.com")
        advanceUntilIdle()

        assertEquals("the scheme must be https or http", vm.state.value.error)
        assertFalse(vm.state.value.isSaveEnabled)

        vm.onSaveClick()
        advanceUntilIdle()
        assertNull(preferencesManager.irohRelayUrl.first())
    }

    @Test
    fun `a valid relay URL is saved trimmed`() = runTest {
        val vm = vm.value
        advanceUntilIdle()

        vm.onRelayUrlChanged("  https://relay.example.com  ")
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertTrue(vm.state.value.isSaveEnabled)

        vm.onSaveClick()
        advanceUntilIdle()

        assertEquals("https://relay.example.com", preferencesManager.irohRelayUrl.first())
    }

    @Test
    fun `an empty relay URL restores the default relay`() = runTest {
        preferencesManager.setIrohRelayUrl("https://relay.example.com")
        val vm = vm.value
        advanceUntilIdle()

        vm.onRelayUrlChanged(" ")
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertTrue(vm.state.value.isSaveEnabled)

        vm.onSaveClick()
        advanceUntilIdle()

        assertNull(preferencesManager.irohRelayUrl.first())
    }

    @Test
    fun `using the default relay removes the saved one`() = runTest {
        preferencesManager.setIrohRelayUrl("https://relay.example.com")
        val vm = vm.value
        advanceUntilIdle()

        vm.onUseDefaultRelayClick()
        advanceUntilIdle()

        assertNull(preferencesManager.irohRelayUrl.first())
    }

    @Test
    fun `nothing can be saved when the iroh library is not available`() = runTest {
        isLibraryAvailable = false
        val vm = vm.value
        advanceUntilIdle()

        vm.onRelayUrlChanged("https://relay.example.com")
        advanceUntilIdle()

        assertFalse(vm.state.value.isLibraryAvailable)
        assertFalse(vm.state.value.isSaveEnabled)
    }

    companion object {
        private const val DEFAULT_RELAY = "https://default.relay.example.com"
    }
}
