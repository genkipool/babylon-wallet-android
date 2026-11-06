package rdx.works.peerdroid.data

import com.radixdlt.sargon.P2pTransport
import com.radixdlt.sargon.P2pTransportMode
import com.radixdlt.sargon.P2pTransportPolicy
import com.radixdlt.sargon.p2pTransportPolicyLinkingTransports
import com.radixdlt.sargon.p2pTransportPolicyMayUse
import com.radixdlt.sargon.p2pTransportPolicyTransportsForLink
import com.radixdlt.sargon.p2pTransportsSendOrder
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.domain.ConnectionIdHolder

/**
 * The transports peerdroid can reach a connector extension with. Their order of preference is Sargon's
 * ([P2pTransport]): use [inPreferenceOrder], never the declaration order.
 */
internal enum class PeerdroidTransport {
    IROH,
    WEBRTC;

    fun toSargon(): P2pTransport = when (this) {
        IROH -> P2pTransport.IROH
        WEBRTC -> P2pTransport.WEB_RTC
    }

    companion object {
        fun from(transport: P2pTransport): PeerdroidTransport = when (transport) {
            P2pTransport.IROH -> IROH
            P2pTransport.WEB_RTC -> WEBRTC
        }
    }
}

/**
 * These transports in Sargon's order of preference (the order a message is tried in), without repetitions.
 */
internal fun Collection<PeerdroidTransport>.inPreferenceOrder(): List<PeerdroidTransport> =
    p2pTransportsSendOrder(map { it.toSargon() }).map(PeerdroidTransport::from)

/**
 * Decides which transports each link uses: the rules are Sargon's ([P2pTransportPolicy]).
 *
 * @param mode the selected [RadixConnectTransport].
 * @param irohCapableConnectionIds the ids ([ConnectionIdHolder.id]) of the links known to support iroh.
 */
internal data class TransportPolicy(
    val mode: RadixConnectTransport,
    val irohCapableConnectionIds: Set<String>
) {

    private val sargonPolicy = P2pTransportPolicy(
        mode = when (mode) {
            RadixConnectTransport.AUTOMATIC -> P2pTransportMode.AUTOMATIC
            RadixConnectTransport.WEBRTC -> P2pTransportMode.WEB_RTC
            RadixConnectTransport.IROH -> P2pTransportMode.IROH
        },
        irohCapableLinkIds = irohCapableConnectionIds.toList()
    )

    /**
     * The transports that connect to the connector extension of [connectionId].
     */
    fun transportsFor(connectionId: ConnectionIdHolder): Set<PeerdroidTransport> =
        p2pTransportPolicyTransportsForLink(sargonPolicy, connectionId.id).map(PeerdroidTransport::from).toSet()

    /**
     * The transports that try to link a new connector extension (nothing is known about it yet), in order of
     * preference: the first one that connects completes the linking (see `P2pLinkingRace`).
     */
    fun linkingTransports(): List<PeerdroidTransport> =
        p2pTransportPolicyLinkingTransports(sargonPolicy).map(PeerdroidTransport::from)

    /**
     * Whether [transport] may connect any link at all.
     */
    fun mayUse(transport: PeerdroidTransport): Boolean = p2pTransportPolicyMayUse(sargonPolicy, transport.toSargon())
}
