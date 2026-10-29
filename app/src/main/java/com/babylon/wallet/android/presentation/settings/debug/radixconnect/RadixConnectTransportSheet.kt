@file:OptIn(ExperimentalMaterial3Api::class)

package com.babylon.wallet.android.presentation.settings.debug.radixconnect

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.babylon.wallet.android.R
import com.babylon.wallet.android.designsystem.theme.RadixTheme
import com.babylon.wallet.android.presentation.ui.RadixWalletPreviewTheme
import com.babylon.wallet.android.presentation.ui.composables.BackIconType
import com.babylon.wallet.android.presentation.ui.composables.DefaultModalSheetLayout
import com.babylon.wallet.android.presentation.ui.composables.DefaultSettingsItem
import com.babylon.wallet.android.presentation.ui.composables.RadixCenteredTopAppBar
import com.babylon.wallet.android.presentation.ui.none
import kotlinx.coroutines.launch
import rdx.works.core.domain.RadixConnectTransport

@Composable
fun RadixConnectTransportSheet(
    modifier: Modifier = Modifier,
    selection: RadixConnectTransport,
    onSelected: (RadixConnectTransport) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val handleOnDismiss: () -> Unit = {
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }
    LaunchedEffect(Unit) {
        sheetState.show()
    }

    RadixConnectTransportSheetContent(
        modifier = modifier,
        sheetState = sheetState,
        selection = selection,
        onSelected = { transport ->
            onSelected(transport)
            handleOnDismiss()
        },
        onDismiss = handleOnDismiss
    )
}

@Composable
private fun RadixConnectTransportSheetContent(
    modifier: Modifier = Modifier,
    sheetState: SheetState,
    selection: RadixConnectTransport,
    onSelected: (RadixConnectTransport) -> Unit,
    onDismiss: () -> Unit
) {
    DefaultModalSheetLayout(
        modifier = modifier.fillMaxSize(),
        onDismissRequest = onDismiss,
        wrapContent = true,
        sheetState = sheetState,
        containerColor = RadixTheme.colors.background,
        sheetContent = {
            Column {
                RadixCenteredTopAppBar(
                    windowInsets = WindowInsets.none,
                    title = stringResource(id = R.string.settings_debugSettings_radixConnectTransport),
                    onBackClick = onDismiss,
                    backIconType = BackIconType.Close
                )

                RadixConnectTransport.entries.forEach { transport ->
                    TransportItem(
                        modifier = Modifier.fillMaxWidth(),
                        transport = transport,
                        isSelected = transport == selection,
                        onSelected = { onSelected(transport) }
                    )
                }
            }
        }
    )
}

@Composable
private fun TransportItem(
    modifier: Modifier = Modifier,
    transport: RadixConnectTransport,
    isSelected: Boolean,
    onSelected: () -> Unit
) {
    DefaultSettingsItem(
        modifier = modifier,
        title = stringResource(id = transport.titleRes()),
        onClick = onSelected,
        trailingIcon = {
            Box(modifier = Modifier.size(24.dp)) {
                if (isSelected) {
                    Icon(
                        painter = painterResource(id = com.babylon.wallet.android.designsystem.R.drawable.ic_check),
                        contentDescription = null,
                        tint = RadixTheme.colors.icon
                    )
                }
            }
        }
    )
}

@StringRes
fun RadixConnectTransport.titleRes(): Int = when (this) {
    RadixConnectTransport.WEBRTC -> R.string.settings_debugSettings_radixConnectTransport_webRtc
    RadixConnectTransport.IROH -> R.string.settings_debugSettings_radixConnectTransport_iroh
    RadixConnectTransport.WEBRTC_AND_IROH -> R.string.settings_debugSettings_radixConnectTransport_webRtcAndIroh
}

@Preview
@Composable
private fun RadixConnectTransportSheetPreview() {
    RadixWalletPreviewTheme {
        RadixConnectTransportSheetContent(
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            selection = RadixConnectTransport.WEBRTC_AND_IROH,
            onSelected = {},
            onDismiss = {}
        )
    }
}
