package com.babylon.wallet.android.presentation.settings.preferences.radixconnect

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.babylon.wallet.android.data.repository.radixconnect.IrohRelayServer

private const val ROUTE_RADIX_CONNECT_SETTINGS = "radix_connect_settings_route"

internal const val ARG_IROH_RELAY_URL = "arg_iroh_relay_url"
internal const val ARG_IROH_RELAY_IS_DEFAULT = "arg_iroh_relay_is_default"
private const val DESTINATION_IROH_RELAY_SERVER = "iroh_relay_server_details_route"
private const val ROUTE_IROH_RELAY_SERVER =
    "$DESTINATION_IROH_RELAY_SERVER?$ARG_IROH_RELAY_URL={$ARG_IROH_RELAY_URL}&$ARG_IROH_RELAY_IS_DEFAULT={$ARG_IROH_RELAY_IS_DEFAULT}"

/**
 * The relay server a details screen shows: null for a new one.
 */
class IrohRelayServerDetailsArgs(
    val relayServer: IrohRelayServer?
) {

    constructor(savedStateHandle: SavedStateHandle) : this(
        relayServer = when {
            savedStateHandle.get<Boolean>(ARG_IROH_RELAY_IS_DEFAULT) == true -> IrohRelayServer.Default
            else -> savedStateHandle.get<String>(ARG_IROH_RELAY_URL)
                ?.takeIf { it.isNotEmpty() }
                ?.let { IrohRelayServer.Custom(it) }
        }
    )
}

fun NavController.radixConnectSettings() {
    navigate(ROUTE_RADIX_CONNECT_SETTINGS) {
        launchSingleTop = true
    }
}

fun NavController.irohRelayServerDetails(relayServer: IrohRelayServer?) {
    val url = (relayServer as? IrohRelayServer.Custom)?.url?.let { Uri.encode(it) }.orEmpty()
    val isDefault = relayServer == IrohRelayServer.Default
    navigate("$DESTINATION_IROH_RELAY_SERVER?$ARG_IROH_RELAY_URL=$url&$ARG_IROH_RELAY_IS_DEFAULT=$isDefault")
}

fun NavGraphBuilder.radixConnectSettings(
    onBackClick: () -> Unit,
    onRelayServerClick: (IrohRelayServer) -> Unit,
    onAddRelayServerClick: () -> Unit
) {
    composable(
        route = ROUTE_RADIX_CONNECT_SETTINGS,
        enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left) },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right) }
    ) {
        RadixConnectSettingsScreen(
            viewModel = hiltViewModel(),
            onBackClick = onBackClick,
            onRelayServerClick = onRelayServerClick,
            onAddRelayServerClick = onAddRelayServerClick
        )
    }
}

fun NavGraphBuilder.irohRelayServerDetails(
    onBackClick: () -> Unit
) {
    composable(
        route = ROUTE_IROH_RELAY_SERVER,
        arguments = listOf(
            navArgument(ARG_IROH_RELAY_URL) {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument(ARG_IROH_RELAY_IS_DEFAULT) {
                type = NavType.BoolType
                defaultValue = false
            }
        ),
        enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left) },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right) }
    ) {
        IrohRelayServerDetailsScreen(
            viewModel = hiltViewModel(),
            onBackClick = onBackClick
        )
    }
}
