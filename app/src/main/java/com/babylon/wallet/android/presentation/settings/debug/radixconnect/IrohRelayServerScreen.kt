package com.babylon.wallet.android.presentation.settings.debug.radixconnect

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.babylon.wallet.android.R
import com.babylon.wallet.android.designsystem.composable.LabelType
import com.babylon.wallet.android.designsystem.composable.RadixPrimaryButton
import com.babylon.wallet.android.designsystem.composable.RadixTextButton
import com.babylon.wallet.android.designsystem.composable.RadixTextField
import com.babylon.wallet.android.designsystem.theme.RadixTheme
import com.babylon.wallet.android.presentation.ui.RadixWalletPreviewTheme
import com.babylon.wallet.android.presentation.ui.composables.RadixBottomBar
import com.babylon.wallet.android.presentation.ui.composables.RadixCenteredTopAppBar
import com.babylon.wallet.android.presentation.ui.composables.statusBarsAndBanner

@Composable
fun IrohRelayServerScreen(
    viewModel: IrohRelayServerViewModel,
    onBackClick: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.oneOffEvent.collect { event ->
            when (event) {
                IrohRelayServerViewModel.Event.Dismiss -> onBackClick()
            }
        }
    }

    IrohRelayServerContent(
        state = state,
        onBackClick = onBackClick,
        onRelayUrlChanged = viewModel::onRelayUrlChanged,
        onSaveClick = viewModel::onSaveClick,
        onUseDefaultRelayClick = viewModel::onUseDefaultRelayClick
    )
}

@Composable
private fun IrohRelayServerContent(
    state: IrohRelayServerViewModel.State,
    modifier: Modifier = Modifier,
    onBackClick: () -> Unit,
    onRelayUrlChanged: (String) -> Unit,
    onSaveClick: () -> Unit,
    onUseDefaultRelayClick: () -> Unit
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                RadixCenteredTopAppBar(
                    title = stringResource(id = R.string.settings_debugSettings_irohRelayServer),
                    onBackClick = onBackClick,
                    windowInsets = WindowInsets.statusBarsAndBanner
                )
                HorizontalDivider(color = RadixTheme.colors.divider)
            }
        },
        bottomBar = {
            RadixBottomBar(
                button = {
                    RadixPrimaryButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = RadixTheme.dimensions.paddingDefault),
                        text = stringResource(id = R.string.common_save),
                        onClick = onSaveClick,
                        enabled = state.isSaveEnabled
                    )
                },
                additionalBottomContent = if (state.isUsingDefaultRelay) {
                    null
                } else {
                    {
                        Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingSmall))
                        RadixTextButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = RadixTheme.dimensions.paddingDefault),
                            text = stringResource(id = R.string.settings_debugSettings_irohRelayServer_useDefault),
                            onClick = onUseDefaultRelayClick
                        )
                    }
                }
            )
        },
        containerColor = RadixTheme.colors.background
    ) { padding ->
        Column(
            modifier = Modifier
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(RadixTheme.dimensions.paddingDefault)
        ) {
            RadixTextField(
                modifier = Modifier.fillMaxWidth(),
                value = state.relayUrl,
                onValueChanged = onRelayUrlChanged,
                enabled = state.isLoaded && state.isLibraryAvailable,
                singleLine = true,
                leftLabel = LabelType.Default(
                    stringResource(id = R.string.settings_debugSettings_irohRelayServer_url)
                ),
                hint = state.defaultRelayUrl,
                error = state.error?.let { reason ->
                    stringResource(id = R.string.settings_debugSettings_irohRelayServer_invalid, reason)
                },
                keyboardOptions = KeyboardOptions.Default.copy(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done
                )
            )

            Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingDefault))

            if (state.isLibraryAvailable) {
                Text(
                    text = stringResource(
                        id = R.string.settings_debugSettings_irohRelayServer_defaultUrl,
                        state.defaultRelayUrl.orEmpty()
                    ),
                    style = RadixTheme.typography.body2HighImportance,
                    color = RadixTheme.colors.text
                )
            } else if (state.isLoaded) {
                Text(
                    text = stringResource(id = R.string.settings_debugSettings_irohRelayServer_defaultUnavailable),
                    style = RadixTheme.typography.body2HighImportance,
                    color = RadixTheme.colors.error
                )
            }

            Spacer(modifier = Modifier.height(RadixTheme.dimensions.paddingSmall))

            Text(
                text = stringResource(id = R.string.settings_debugSettings_irohRelayServer_info),
                style = RadixTheme.typography.body2Regular,
                color = RadixTheme.colors.textSecondary
            )
        }
    }
}

@Preview
@Composable
private fun IrohRelayServerPreview() {
    RadixWalletPreviewTheme {
        IrohRelayServerContent(
            state = IrohRelayServerViewModel.State(
                isLoaded = true,
                isLibraryAvailable = true,
                relayUrl = "ftp://relay.example.com",
                savedRelayUrl = "https://relay.example.com",
                defaultRelayUrl = "https://euc1-1.relay.n0.iroh.link./",
                error = "the scheme must be https or http"
            ),
            onBackClick = {},
            onRelayUrlChanged = {},
            onSaveClick = {},
            onUseDefaultRelayClick = {}
        )
    }
}
