package com.babylon.wallet.android.presentation.settings.debug.radixconnect

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

private const val ROUTE_IROH_RELAY_SERVER = "settings_debug_iroh_relay_server"

fun NavController.irohRelayServer() {
    navigate(ROUTE_IROH_RELAY_SERVER) {
        launchSingleTop = true
    }
}

fun NavGraphBuilder.irohRelayServer(
    onBackClick: () -> Unit
) {
    composable(
        route = ROUTE_IROH_RELAY_SERVER,
        enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left) },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right) }
    ) {
        IrohRelayServerScreen(
            viewModel = hiltViewModel(),
            onBackClick = onBackClick
        )
    }
}
