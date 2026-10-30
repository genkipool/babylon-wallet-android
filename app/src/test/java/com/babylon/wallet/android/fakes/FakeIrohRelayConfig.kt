package com.babylon.wallet.android.fakes

import rdx.works.peerdroid.data.iroh.IrohRelayConfig

/**
 * Validates like the iroh library for the cases the tests need: https or http, with a host.
 */
class FakeIrohRelayConfig(
    var isLibraryAvailable: Boolean = true
) : IrohRelayConfig {

    override fun defaultRelayUrl(): String {
        check(isLibraryAvailable) { "the radix-connect-iroh native library is not available" }
        return DEFAULT_RELAY
    }

    override fun validateRelayUrl(relayUrl: String): String? {
        check(isLibraryAvailable) { "the radix-connect-iroh native library is not available" }
        return when {
            !relayUrl.startsWith("https://") && !relayUrl.startsWith("http://") -> "the scheme must be https or http"
            relayUrl.substringAfter("://").isEmpty() -> "the URL has no host"
            else -> null
        }
    }

    companion object {
        const val DEFAULT_RELAY = "https://default.relay.example.com"
    }
}
