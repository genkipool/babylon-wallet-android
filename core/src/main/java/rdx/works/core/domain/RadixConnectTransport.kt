package rdx.works.core.domain

private const val LITERAL_WEBRTC = "webrtc"
private const val LITERAL_IROH = "iroh"
private const val LITERAL_WEBRTC_AND_IROH = "webrtc_and_iroh"

/**
 * The transport(s) Radix Connect uses to talk to the Connector Extension.
 */
enum class RadixConnectTransport(
    private val literal: String
) {
    /**
     * WebRTC data channels negotiated through the signaling server.
     */
    WEBRTC(literal = LITERAL_WEBRTC),

    /**
     * QUIC connections through an iroh relay server.
     */
    IROH(literal = LITERAL_IROH),

    /**
     * Both transports at the same time. Each message is sent once, over whichever transport is connected.
     */
    WEBRTC_AND_IROH(literal = LITERAL_WEBRTC_AND_IROH);

    val usesWebRtc: Boolean
        get() = this == WEBRTC || this == WEBRTC_AND_IROH

    val usesIroh: Boolean
        get() = this == IROH || this == WEBRTC_AND_IROH

    internal fun toLiteral() = literal

    companion object {
        val DEFAULT = WEBRTC

        /**
         * A missing or unknown value (e.g. one stored by a newer version of the app) falls back to [DEFAULT].
         */
        internal fun fromLiteral(literal: String?): RadixConnectTransport = entries.firstOrNull { it.literal == literal } ?: DEFAULT
    }
}
