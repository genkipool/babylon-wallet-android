package com.babylon.wallet.android.presentation.settings.preferences.radixconnect

import com.babylon.wallet.android.data.repository.radixconnect.IrohRelayServer
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.domain.ConnectionIdHolder
import rdx.works.peerdroid.domain.IrohPath
import rdx.works.peerdroid.domain.IrohSessionDiagnostics
import rdx.works.peerdroid.domain.LinkDiagnostics
import rdx.works.peerdroid.domain.PeerConnectionStatus
import rdx.works.peerdroid.domain.TransportDiagnostics
import rdx.works.peerdroid.domain.shortId
import java.util.Locale

/**
 * The diagnostics of one linked connector, with its name.
 */
data class ConnectorDiagnostics(
    val name: String,
    val diagnostics: LinkDiagnostics
) {
    val shortId: String
        get() = ConnectionIdHolder(diagnostics.connectionId).shortId
}

/**
 * A plain text report of the Radix Connect diagnostics, for bug reports. It holds no secrets: no passwords or keys,
 * no message contents, only the short form of the connection ids.
 */
object RadixConnectDiagnosticsReport {

    fun build(
        appVersion: String,
        transport: RadixConnectTransport,
        relayServer: IrohRelayServer?,
        connectors: List<ConnectorDiagnostics>
    ): String = buildString {
        appendLine("Radix Connect diagnostics")
        appendLine("App version: $appVersion")
        appendLine("Connection method: ${transport.name.lowercase(Locale.ROOT)}")
        appendLine("iroh relay server: ${relayServer.describe()}")
        appendLine("Connectors: ${connectors.size}")
        connectors.forEach { connector ->
            appendLine()
            appendLine("\"${connector.name}\" (link ${connector.shortId}): ${connector.diagnostics.status.describe()}")
            if (connector.diagnostics.transports.isEmpty()) {
                appendLine("  no transport")
            }
            connector.diagnostics.transports.forEach { transportDiagnostics ->
                appendLine("  ${transportDiagnostics.describe()}")
            }
        }
    }.trimEnd()

    fun TransportDiagnostics.describe(): String = when (this) {
        is TransportDiagnostics.WebRtc -> listOf(
            "WebRTC: ${status.describe()}",
            "signaling server ${signalingServer ?: "-"}",
            "last error: ${lastError ?: "none"}"
        ).joinToString(", ")

        is TransportDiagnostics.Iroh -> listOfNotNull(
            "iroh: ${status.describe()}",
            session?.let { "relay ${it.relayDescription()} (${if (it.isRelayConnected) "connected" else "NOT connected"})" },
            session?.relayError?.let { "relay error: $it" },
            session?.path?.let { "path ${it.describe()}" },
            session?.rttMs?.let { "RTT $it ms" },
            session?.let { "failed attempts ${it.failedAttempts}" },
            session?.connectedForMs?.let { "connected for ${it / MILLIS_PER_SECOND} s" },
            "last error: ${lastError ?: "none"}"
        ).joinToString(", ")
    }

    private fun IrohPath.describe() = when (this) {
        IrohPath.DIRECT -> "direct"
        IrohPath.RELAY -> "relay"
    }

    private fun PeerConnectionStatus?.describe() = this?.name?.lowercase(Locale.ROOT) ?: "not running"

    private fun IrohRelayServer?.describe() = when (this) {
        is IrohRelayServer.Custom -> url
        IrohRelayServer.Public, null -> "public (closest, n0)"
    }

    // The public relay this end connected to, or the custom one.
    private fun IrohSessionDiagnostics.relayDescription() = if (usesPublicRelays) {
        "public (relay ${relayUrl ?: "not chosen yet"})"
    } else {
        relayUrl ?: "-"
    }

    private const val MILLIS_PER_SECOND = 1_000
}
