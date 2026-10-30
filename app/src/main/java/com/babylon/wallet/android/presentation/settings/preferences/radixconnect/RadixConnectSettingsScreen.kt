package com.babylon.wallet.android.presentation.settings.preferences.radixconnect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babylon.wallet.android.R
import com.babylon.wallet.android.data.repository.radixconnect.IrohRelayServer
import com.babylon.wallet.android.data.repository.radixconnect.IrohRelayServers
import com.babylon.wallet.android.designsystem.composable.RadixSecondaryButton
import com.babylon.wallet.android.designsystem.theme.RadixTheme
import com.babylon.wallet.android.presentation.settings.preferences.radixconnect.RadixConnectDiagnosticsReport.describe
import com.babylon.wallet.android.presentation.ui.RadixWalletPreviewTheme
import com.babylon.wallet.android.presentation.ui.composables.DSR
import com.babylon.wallet.android.presentation.ui.composables.DefaultSettingsItem
import com.babylon.wallet.android.presentation.ui.composables.RadixCenteredTopAppBar
import com.babylon.wallet.android.presentation.ui.composables.statusBarsAndBanner
import com.babylon.wallet.android.presentation.ui.modifier.throttleClickable
import com.babylon.wallet.android.utils.copyToClipboard
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.peerdroid.domain.LinkDiagnostics
import rdx.works.peerdroid.domain.PeerConnectionStatus
import rdx.works.peerdroid.domain.TransportDiagnostics

@Composable
fun RadixConnectSettingsScreen(
    viewModel: RadixConnectSettingsViewModel,
    onBackClick: () -> Unit,
    onRelayServerClick: (IrohRelayServer) -> Unit,
    onAddRelayServerClick: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connectorDiagnostics by viewModel.connectorDiagnostics.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val copiedMessage = stringResource(id = R.string.addressAction_copiedToClipboard)

    RadixConnectSettingsContent(
        state = state,
        connectorDiagnostics = connectorDiagnostics,
        onBackClick = onBackClick,
        onTransportSelected = viewModel::onTransportSelected,
        onRelayServerClick = onRelayServerClick,
        onAddRelayServerClick = onAddRelayServerClick,
        onCopyDiagnosticsClick = {
            context.copyToClipboard(
                label = "Radix Connect diagnostics",
                value = viewModel.diagnosticsReport(),
                successMessage = copiedMessage
            )
        }
    )
}

@Composable
private fun RadixConnectSettingsContent(
    state: RadixConnectSettingsViewModel.State,
    connectorDiagnostics: ImmutableList<ConnectorDiagnostics>?,
    modifier: Modifier = Modifier,
    onBackClick: () -> Unit,
    onTransportSelected: (RadixConnectTransport) -> Unit,
    onRelayServerClick: (IrohRelayServer) -> Unit,
    onAddRelayServerClick: () -> Unit,
    onCopyDiagnosticsClick: () -> Unit
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                RadixCenteredTopAppBar(
                    title = stringResource(id = R.string.preferences_radixConnect_title),
                    onBackClick = onBackClick,
                    windowInsets = WindowInsets.statusBarsAndBanner
                )
                HorizontalDivider(color = RadixTheme.colors.divider)
            }
        },
        containerColor = RadixTheme.colors.backgroundSecondary
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding
        ) {
            item { SectionTitle(text = stringResource(id = R.string.preferences_radixConnect_connectionMethod)) }
            RadixConnectTransport.entries.forEach { transport ->
                item {
                    TransportItem(
                        transport = transport,
                        isSelected = transport == state.transport,
                        onClick = { onTransportSelected(transport) }
                    )
                    HorizontalDivider(color = RadixTheme.colors.divider)
                }
            }

            item { SectionTitle(text = stringResource(id = R.string.preferences_radixConnect_relays_title)) }
            state.relayServers?.let { relayServers ->
                relayServerItems(
                    relayServers = relayServers,
                    publicRelayUrls = state.publicRelayUrls,
                    onRelayServerClick = onRelayServerClick
                )
            }
            item {
                Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingDefault))
                RadixSecondaryButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RadixTheme.dimensions.paddingDefault),
                    text = stringResource(id = R.string.preferences_radixConnect_relays_add),
                    onClick = onAddRelayServerClick
                )
                Text(
                    modifier = Modifier.padding(all = RadixTheme.dimensions.paddingDefault),
                    text = stringResource(id = R.string.preferences_radixConnect_info),
                    style = RadixTheme.typography.body2Regular,
                    color = RadixTheme.colors.textSecondary
                )
            }

            connectorDiagnostics?.let { connectors ->
                diagnosticsItems(connectors = connectors, onCopyDiagnosticsClick = onCopyDiagnosticsClick)
            }
        }
    }
}

private fun LazyListScope.relayServerItems(
    relayServers: IrohRelayServers,
    publicRelayUrls: ImmutableList<String>?,
    onRelayServerClick: (IrohRelayServer) -> Unit
) {
    item { ListLabel(text = stringResource(id = R.string.preferences_radixConnect_relays_current)) }
    item {
        RelayServerView(
            relayServer = relayServers.current,
            publicRelayUrls = publicRelayUrls,
            onClick = { onRelayServerClick(relayServers.current) }
        )
    }
    if (relayServers.others.isNotEmpty()) {
        item { ListLabel(text = stringResource(id = R.string.preferences_radixConnect_relays_others)) }
    }
    relayServers.others.forEachIndexed { index, relayServer ->
        item {
            RelayServerView(
                relayServer = relayServer,
                publicRelayUrls = publicRelayUrls,
                onClick = { onRelayServerClick(relayServer) }
            )
            if (index < relayServers.others.lastIndex) {
                HorizontalDivider(
                    modifier = Modifier
                        .background(RadixTheme.colors.card)
                        .padding(horizontal = RadixTheme.dimensions.paddingDefault),
                    color = RadixTheme.colors.divider
                )
            }
        }
    }
}

private fun LazyListScope.diagnosticsItems(
    connectors: List<ConnectorDiagnostics>,
    onCopyDiagnosticsClick: () -> Unit
) {
    item { SectionTitle(text = stringResource(id = R.string.preferences_radixConnect_diagnostics_title)) }
    if (connectors.isEmpty()) {
        item {
            Text(
                modifier = Modifier.padding(horizontal = RadixTheme.dimensions.paddingDefault),
                text = stringResource(id = R.string.preferences_radixConnect_diagnostics_empty),
                style = RadixTheme.typography.body2Regular,
                color = RadixTheme.colors.textSecondary
            )
        }
    }
    connectors.forEach { connector ->
        item {
            ConnectorDiagnosticsView(connector = connector)
            Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingSmall))
        }
    }
    item {
        Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingDefault))
        RadixSecondaryButton(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RadixTheme.dimensions.paddingDefault),
            text = stringResource(id = R.string.preferences_radixConnect_diagnostics_copy),
            onClick = onCopyDiagnosticsClick
        )
        Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingXLarge))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        modifier = Modifier.padding(
            start = RadixTheme.dimensions.paddingDefault,
            end = RadixTheme.dimensions.paddingDefault,
            top = RadixTheme.dimensions.paddingLarge,
            bottom = RadixTheme.dimensions.paddingSmall
        ),
        text = text,
        style = RadixTheme.typography.body1Link,
        color = RadixTheme.colors.textSecondary
    )
}

@Composable
private fun ListLabel(text: String) {
    Text(
        modifier = Modifier.padding(
            horizontal = RadixTheme.dimensions.paddingDefault,
            vertical = RadixTheme.dimensions.paddingSmall
        ),
        text = text,
        style = RadixTheme.typography.body1HighImportance,
        color = RadixTheme.colors.text
    )
}

@Composable
private fun TransportItem(
    transport: RadixConnectTransport,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    DefaultSettingsItem(
        modifier = Modifier.fillMaxWidth(),
        title = stringResource(id = transport.titleRes()),
        subtitle = stringResource(id = transport.subtitleRes()),
        onClick = onClick,
        trailingIcon = {
            Box(modifier = Modifier.size(24.dp)) {
                if (isSelected) {
                    Icon(
                        painter = painterResource(id = DSR.ic_check),
                        contentDescription = null,
                        tint = RadixTheme.colors.icon
                    )
                }
            }
        }
    )
}

@Composable
private fun RelayServerView(
    relayServer: IrohRelayServer,
    publicRelayUrls: ImmutableList<String>?,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(color = RadixTheme.colors.card)
            .throttleClickable(onClick = onClick)
            .padding(
                start = RadixTheme.dimensions.paddingDefault,
                end = RadixTheme.dimensions.paddingSmall,
                top = RadixTheme.dimensions.paddingDefault,
                bottom = RadixTheme.dimensions.paddingDefault
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RadixTheme.dimensions.paddingSmall)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            val (title, subtitle) = when (relayServer) {
                IrohRelayServer.Public -> stringResource(id = R.string.preferences_radixConnect_relays_public) to
                    (publicRelayUrls?.relayHosts() ?: stringResource(id = R.string.preferences_radixConnect_relay_unavailable))

                is IrohRelayServer.Custom -> relayServer.url to null
            }
            Text(
                text = title,
                style = RadixTheme.typography.body1HighImportance,
                color = RadixTheme.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = RadixTheme.typography.body2Regular,
                    color = RadixTheme.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Icon(
            painter = painterResource(id = DSR.ic_chevron_right),
            contentDescription = null,
            tint = RadixTheme.colors.iconTertiary
        )
    }
}

@Composable
private fun ConnectorDiagnosticsView(connector: ConnectorDiagnostics) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(color = RadixTheme.colors.card)
            .padding(all = RadixTheme.dimensions.paddingDefault),
        verticalArrangement = Arrangement.spacedBy(RadixTheme.dimensions.paddingXSmall)
    ) {
        Text(
            text = "${connector.name} · ${connector.diagnostics.status?.name?.lowercase() ?: "not running"}",
            style = RadixTheme.typography.body1HighImportance,
            color = RadixTheme.colors.text
        )
        connector.diagnostics.transports.forEach { transport ->
            Text(
                text = transport.describe(),
                style = RadixTheme.typography.body2Regular,
                color = if (transport.lastError == null) RadixTheme.colors.textSecondary else RadixTheme.colors.error
            )
        }
    }
}

@Preview
@Composable
private fun RadixConnectSettingsPreview() {
    RadixWalletPreviewTheme {
        RadixConnectSettingsContent(
            state = RadixConnectSettingsViewModel.State(
                transport = RadixConnectTransport.AUTOMATIC,
                relayServers = IrohRelayServers(
                    current = IrohRelayServer.Custom("https://relay.example.com"),
                    others = listOf(IrohRelayServer.Public)
                ),
                publicRelayUrls = persistentListOf("https://euc1-1.relay.n0.iroh.link./", "https://use1-1.relay.n0.iroh.link./")
            ),
            connectorDiagnostics = persistentListOf(
                ConnectorDiagnostics(
                    name = "Chrome",
                    diagnostics = LinkDiagnostics(
                        connectionId = "1a2b3c4d5e6f",
                        status = PeerConnectionStatus.OPEN,
                        transports = listOf(
                            TransportDiagnostics.WebRtc(
                                status = PeerConnectionStatus.OPEN,
                                lastError = null,
                                signalingServer = "wss://signaling.example.com"
                            )
                        )
                    )
                )
            ),
            onBackClick = {},
            onTransportSelected = {},
            onRelayServerClick = {},
            onAddRelayServerClick = {},
            onCopyDiagnosticsClick = {}
        )
    }
}
