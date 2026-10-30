package rdx.works.peerdroid.messagechunking

import com.radixdlt.sargon.extensions.hex
import rdx.works.core.hash
import rdx.works.peerdroid.data.PackageDto
import rdx.works.peerdroid.data.describe
import timber.log.Timber

private const val ERROR_MESSAGE_HASHES_MISMATCH = "Message hashes mismatch"
private const val CHUNK_SIZE = 15441

fun splitMessage(messageInByteArray: ByteArray): List<PackageDto> = messageInByteArray.splitMessage(
    chunkSize = CHUNK_SIZE
)

fun assembleChunks(
    messageId: String,
    chunks: List<PackageDto.Chunk>
): ByteArray = chunks.assembleChunks(messageId)

fun verifyAssembledMessage(
    assembledMessage: ByteArray,
    expectedHashOfMessage: String
): Result<Unit> {
    return try {
        if (!expectedHashOfMessage.contentEquals(assembledMessage.hash().hex)) {
            Timber.d("📯 🧱 failed to verify hash of assembled message: hash mismatch")
            return Result.failure(Throwable(ERROR_MESSAGE_HASHES_MISMATCH))
        }

        Timber.d("📯 🧱 hash of assembled message verified successfully")
        Result.success(Unit)
    } catch (exception: Exception) {
        Timber.e("📯 🧱 failed to verify hash of assembled message: ${exception.describe()}")
        Result.failure(
            Throwable("no metadata chunk")
        )
    }
}
