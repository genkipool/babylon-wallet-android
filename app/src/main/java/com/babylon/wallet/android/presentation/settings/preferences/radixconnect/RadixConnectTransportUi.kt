package com.babylon.wallet.android.presentation.settings.preferences.radixconnect

import androidx.annotation.StringRes
import com.babylon.wallet.android.R
import rdx.works.core.domain.RadixConnectTransport

@StringRes
fun RadixConnectTransport.titleRes(): Int = when (this) {
    RadixConnectTransport.AUTOMATIC -> R.string.preferences_radixConnect_automatic_title
    RadixConnectTransport.WEBRTC -> R.string.preferences_radixConnect_webRtc_title
    RadixConnectTransport.IROH -> R.string.preferences_radixConnect_iroh_title
}

@StringRes
fun RadixConnectTransport.subtitleRes(): Int = when (this) {
    RadixConnectTransport.AUTOMATIC -> R.string.preferences_radixConnect_automatic_subtitle
    RadixConnectTransport.WEBRTC -> R.string.preferences_radixConnect_webRtc_subtitle
    RadixConnectTransport.IROH -> R.string.preferences_radixConnect_iroh_subtitle
}
