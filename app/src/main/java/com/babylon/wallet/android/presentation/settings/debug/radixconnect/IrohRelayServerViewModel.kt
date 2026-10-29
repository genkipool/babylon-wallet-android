package com.babylon.wallet.android.presentation.settings.debug.radixconnect

import androidx.lifecycle.viewModelScope
import com.babylon.wallet.android.di.coroutines.DefaultDispatcher
import com.babylon.wallet.android.presentation.common.OneOffEvent
import com.babylon.wallet.android.presentation.common.OneOffEventHandler
import com.babylon.wallet.android.presentation.common.OneOffEventHandlerImpl
import com.babylon.wallet.android.presentation.common.StateViewModel
import com.babylon.wallet.android.presentation.common.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rdx.works.core.preferences.PreferencesManager
import rdx.works.peerdroid.data.iroh.IrohRelayConfig
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class IrohRelayServerViewModel @Inject constructor(
    private val preferencesManager: PreferencesManager,
    private val irohRelayConfig: IrohRelayConfig,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : StateViewModel<IrohRelayServerViewModel.State>(),
    OneOffEventHandler<IrohRelayServerViewModel.Event> by OneOffEventHandlerImpl() {

    private var validationJob: Job? = null

    override fun initialState(): State = State()

    init {
        viewModelScope.launch {
            // The first call loads the native library: keep it off the main thread.
            val defaultRelayUrl = withContext(defaultDispatcher) {
                runCatching { irohRelayConfig.defaultRelayUrl() }
                    .onFailure { error -> Timber.w("iroh library unavailable: ${error.javaClass.simpleName}") }
                    .getOrNull()
            }
            val savedRelayUrl = preferencesManager.irohRelayUrl.first()
            _state.update { state ->
                state.copy(
                    isLoaded = true,
                    isLibraryAvailable = defaultRelayUrl != null,
                    defaultRelayUrl = defaultRelayUrl,
                    savedRelayUrl = savedRelayUrl,
                    relayUrl = savedRelayUrl.orEmpty()
                )
            }
            validate(savedRelayUrl.orEmpty())
        }
    }

    fun onRelayUrlChanged(value: String) {
        _state.update { state -> state.copy(relayUrl = value, isSaveEnabled = false) }
        validate(value)
    }

    fun onSaveClick() {
        // Enabled only once exactly this URL was validated.
        val state = _state.value
        if (!state.isSaveEnabled) return

        viewModelScope.launch {
            preferencesManager.setIrohRelayUrl(state.relayUrl.trim().ifEmpty { null })
            sendEvent(Event.Dismiss)
        }
    }

    fun onUseDefaultRelayClick() {
        viewModelScope.launch {
            preferencesManager.setIrohRelayUrl(null)
            sendEvent(Event.Dismiss)
        }
    }

    // The native validation runs off the main thread, and only once the library is known to be available.
    private fun validate(relayUrl: String) {
        validationJob?.cancel()
        val state = _state.value
        if (!state.isLoaded || !state.isLibraryAvailable) return

        validationJob = viewModelScope.launch {
            val candidate = relayUrl.trim()
            val error = if (candidate.isEmpty()) null else withContext(defaultDispatcher) { validationError(candidate) }
            _state.update { current ->
                if (current.relayUrl != relayUrl) {
                    current
                } else {
                    current.copy(
                        error = error,
                        isSaveEnabled = error == null && candidate.ifEmpty { null } != current.savedRelayUrl
                    )
                }
            }
        }
    }

    private fun validationError(relayUrl: String): String? = runCatching { irohRelayConfig.validateRelayUrl(relayUrl) }
        .getOrElse { error -> error.message ?: error.javaClass.simpleName }

    data class State(
        val isLoaded: Boolean = false,
        val isLibraryAvailable: Boolean = false,
        // What the user types; empty means the default relay.
        val relayUrl: String = "",
        val savedRelayUrl: String? = null,
        val defaultRelayUrl: String? = null,
        // Why the typed URL is not usable.
        val error: String? = null,
        val isSaveEnabled: Boolean = false
    ) : UiState {

        val isUsingDefaultRelay: Boolean
            get() = savedRelayUrl == null
    }

    sealed interface Event : OneOffEvent {

        data object Dismiss : Event
    }
}
