package rdx.works.peerdroid.data

import kotlinx.coroutines.flow.Flow
import rdx.works.core.domain.RadixConnectTransport

/**
 * The Radix Connect transport settings peerdroid follows. Provided by the app.
 */
interface RadixConnectTransportSettings {

    /**
     * The transport(s) to use for linked connectors.
     */
    val transport: Flow<RadixConnectTransport>

    /**
     * The iroh relay server to use, or null for the library's default relay.
     */
    val irohRelayUrl: Flow<String?>
}
