package rdx.works.peerdroid.data.iroh

import android.content.Context
import com.radixdlt.connect.iroh.IrohConnectionState
import com.radixdlt.connect.iroh.IrohException
import com.radixdlt.connect.iroh.IrohLogLevel
import com.radixdlt.connect.iroh.IrohLogSink
import com.radixdlt.connect.iroh.IrohPathKind
import com.radixdlt.connect.iroh.IrohRole
import com.radixdlt.connect.iroh.IrohSession
import com.radixdlt.connect.iroh.IrohSessionConfig
import com.radixdlt.connect.iroh.IrohSessionEvent
import com.radixdlt.connect.iroh.RadixConnectIrohAndroid
import com.radixdlt.connect.iroh.irohInstallLogSink
import com.radixdlt.connect.iroh.irohPublicRelayUrls
import com.radixdlt.connect.iroh.irohValidateRelayUrl
import com.radixdlt.sargon.RadixConnectPassword
import com.radixdlt.sargon.extensions.bytes
import rdx.works.peerdroid.BuildConfig
import rdx.works.peerdroid.domain.IrohPath
import rdx.works.peerdroid.domain.IrohSessionDiagnostics
import rdx.works.peerdroid.domain.MessageNotSentException
import timber.log.Timber

/**
 * [IrohSessionFactory] backed by the radix-connect-iroh native library.
 */
internal class NativeIrohSessionFactory(
    private val applicationContext: Context
) : IrohSessionFactory {

    @Volatile
    private var isLibraryInitialised = false

    override fun publicRelayUrls(): List<String> = withNativeLibrary { irohPublicRelayUrls() }

    override fun validateRelayUrl(relayUrl: String): String? = withNativeLibrary { irohValidateRelayUrl(relayUrl) }

    override suspend fun startWalletSession(password: RadixConnectPassword, relayUrl: String?): IrohSessionHandle {
        initialiseLibrary()
        // No relay URL: n0's public relays.
        val config = IrohSessionConfig(relayUrl = relayUrl)
        val passwordBytes = password.toByteArray()
        val session = try {
            withNativeLibrary { IrohSession.start(password = passwordBytes, role = IrohRole.WALLET, config = config) }
        } finally {
            // The library copied and parsed the password (and wipes its own copy): do not leave ours around.
            passwordBytes.fill(0)
        }
        return NativeIrohSessionHandle(session)
    }

    // Once per process, before the first session.
    private fun initialiseLibrary() {
        if (isLibraryInitialised) return
        synchronized(this) {
            if (isLibraryInitialised) return
            withNativeLibrary {
                RadixConnectIrohAndroid.installAndroidContext(applicationContext)
                irohInstallLogSink(
                    sink = TimberIrohLogSink,
                    maxLevel = if (BuildConfig.DEBUG_MODE) IrohLogLevel.DEBUG else IrohLogLevel.WARN
                )
            }
            isLibraryInitialised = true
        }
    }

    // Sargon only exposes the password as a fresh immutable List<UByte>, which cannot be wiped: it is dropped right
    // away. The ByteArray handed to the library is wiped by the caller.
    private fun RadixConnectPassword.toByteArray(): ByteArray {
        val bytes = value.bytes
        return ByteArray(bytes.size) { index -> bytes[index].toByte() }
    }

    /**
     * A native library that cannot be loaded (e.g. a missing ABI) must fail the iroh transport, not crash the app.
     */
    private inline fun <T> withNativeLibrary(block: () -> T): T = try {
        block()
    } catch (error: LinkageError) {
        throw IllegalStateException("the radix-connect-iroh native library is not available", error)
    }
}

private class NativeIrohSessionHandle(
    private val session: IrohSession
) : IrohSessionHandle {

    override suspend fun nextEvent(): IrohEvent? = when (val event = session.nextEvent()) {
        null -> null
        is IrohSessionEvent.StateChanged -> IrohEvent.StateChanged(event.state.toIrohConnectionStatus())
        is IrohSessionEvent.Message -> IrohEvent.Message(event.message)
    }

    override fun status(): IrohConnectionStatus = session.state().toIrohConnectionStatus()

    override fun diagnostics(): IrohSessionDiagnostics = session.diagnostics().let { diagnostics ->
        IrohSessionDiagnostics(
            relayUrl = diagnostics.relayUrl,
            usesPublicRelays = diagnostics.publicRelays,
            isRelayConnected = diagnostics.relayConnected,
            relayError = diagnostics.relayError,
            path = when (diagnostics.path) {
                IrohPathKind.DIRECT -> IrohPath.DIRECT
                IrohPathKind.RELAY -> IrohPath.RELAY
                null -> null
            },
            rttMs = diagnostics.rttMs?.toLong(),
            failedAttempts = diagnostics.failedAttempts.toInt(),
            lastError = diagnostics.lastError,
            connectedForMs = diagnostics.connectedForMs?.toLong(),
            summary = diagnostics.summary
        )
    }

    override suspend fun send(message: String) {
        try {
            session.send(message)
        } catch (exception: IrohException) {
            throw when (exception) {
                // Nothing was handed to the connection: safe to send over another transport.
                is IrohException.NotConnected,
                is IrohException.Closed -> MessageNotSentException("iroh did not send the message", exception)
                // Timeout, Rejected, ConnectionLost: the peer may have received it. MessageTooLarge: nothing was sent,
                // but the connector extension treats it as permanent (failedToPrepareMessage), so no fallback either.
                else -> exception
            }
        }
    }

    override suspend fun networkChanged() {
        session.networkChanged()
    }

    override suspend fun shutdownAndClose() {
        try {
            session.shutdown()
        } finally {
            session.close()
        }
    }

    private fun IrohConnectionState.toIrohConnectionStatus() = when (this) {
        IrohConnectionState.CONNECTING -> IrohConnectionStatus.CONNECTING
        IrohConnectionState.CONNECTED -> IrohConnectionStatus.CONNECTED
        IrohConnectionState.DISCONNECTED -> IrohConnectionStatus.DISCONNECTED
    }
}

/**
 * Forwards the library's logs to Timber. The library never logs passwords, keys or message contents.
 */
private object TimberIrohLogSink : IrohLogSink {

    override fun log(level: IrohLogLevel, target: String, message: String) {
        val tree = Timber.tag(LOG_TAG)
        val line = "$target: $message"
        when (level) {
            IrohLogLevel.ERROR -> tree.e(line)
            IrohLogLevel.WARN -> tree.w(line)
            IrohLogLevel.INFO -> tree.i(line)
            IrohLogLevel.DEBUG -> tree.d(line)
            IrohLogLevel.TRACE -> tree.v(line)
        }
    }

    private const val LOG_TAG = "RadixConnectIroh"
}
