package com.babylon.wallet.android.data.dapp

import com.babylon.wallet.android.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import rdx.works.core.domain.RadixConnectTransport
import rdx.works.core.preferences.PreferencesManager
import rdx.works.peerdroid.data.RadixConnectTransportSettings
import javax.inject.Inject

/**
 * The Radix Connect transport settings, editable in the debug settings. Builds without experimental features (where
 * the debug settings are not available) always use the default transport and relay.
 */
class RadixConnectTransportSettingsImpl internal constructor(
    preferencesManager: PreferencesManager,
    areExperimentalFeaturesEnabled: Boolean
) : RadixConnectTransportSettings {

    @Inject
    constructor(preferencesManager: PreferencesManager) : this(
        preferencesManager = preferencesManager,
        areExperimentalFeaturesEnabled = BuildConfig.EXPERIMENTAL_FEATURES_ENABLED
    )

    override val transport: Flow<RadixConnectTransport> = if (areExperimentalFeaturesEnabled) {
        preferencesManager.radixConnectTransport
    } else {
        flowOf(RadixConnectTransport.DEFAULT)
    }

    override val irohRelayUrl: Flow<String?> = if (areExperimentalFeaturesEnabled) {
        preferencesManager.irohRelayUrl
    } else {
        flowOf(null)
    }
}
