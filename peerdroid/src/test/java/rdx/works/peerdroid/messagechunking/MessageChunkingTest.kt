package rdx.works.peerdroid.messagechunking

import com.radixdlt.sargon.extensions.hex
import io.ktor.util.encodeBase64
import org.junit.Assert
import org.junit.Test
import rdx.works.core.hash
import rdx.works.peerdroid.data.PackageDto
import kotlin.random.Random

class MessageChunkingTest {

    @Test
    fun givenOneMbMessageArray_WhenItsSplitAndAssembled_VerifyAssembleSuccessWithTheHashOfTheMetadata() {
        // given
        val oneMb = 1024 * 1024
        val oneMbByteArray = Random.nextBytes(oneMb)

        // when
        val chunks = splitMessage(oneMbByteArray)
        val metaData = chunks.filterIsInstance<PackageDto.MetaData>().first()
        val assembledMessage = assembleChunks(
            metaData.messageId,
            chunks.filterIsInstance<PackageDto.Chunk>()
        )
        val result = verifyAssembledMessage(assembledMessage, metaData.hashOfMessage)

        // then
        Assert.assertTrue(result.isSuccess)
        Assert.assertEquals(oneMbByteArray.hash().hex, metaData.hashOfMessage)
    }

    @Test
    fun givenOneMbMessageArray_WhenItsSplitAndAssembled_VerifyAssembledMessageIsEqualInitialMessage() {
        // given
        val oneMb = 1024 * 1024
        val oneMbByteArray = Random.nextBytes(oneMb)

        // when
        val chunks = splitMessage(oneMbByteArray)
        val messageId = chunks.filterIsInstance<PackageDto.MetaData>().first().messageId

        val assembledMessage = assembleChunks(messageId, chunks.filterIsInstance<PackageDto.Chunk>())

        // then
        val areEqual = oneMbByteArray.contentEquals(assembledMessage)
        Assert.assertTrue(areEqual)
    }

    @Test
    fun givenOneMbMessageArray_WhenItsSplitAndHashIsTampered_VerifyErrorOnAssemble() {
        // given
        val oneMb = 1024 * 1024
        val oneMbByteArray = Random.nextBytes(oneMb)

        // when
        val chunks = splitMessage(oneMbByteArray).toMutableList()
        val metaData = chunks.filterIsInstance<PackageDto.MetaData>().first()
        val tamperedMetaData = metaData.copy(hashOfMessage = "abc".toByteArray().hash().hex)
        chunks[chunks.indexOf(metaData)] = tamperedMetaData

        val assembledMessage = assembleChunks(metaData.messageId, chunks.filterIsInstance<PackageDto.Chunk>())
        val result = verifyAssembledMessage(assembledMessage, tamperedMetaData.hashOfMessage)

        // then
        Assert.assertTrue(result.isFailure)
    }

    @Test
    fun givenOneMbMessageArray_WhenAChunkIsTampered_VerifyErrorOnAssemble() {
        // given
        val oneMb = 1024 * 1024
        val oneMbByteArray = Random.nextBytes(oneMb)

        // when
        val chunks = splitMessage(oneMbByteArray).toMutableList()
        val metaData = chunks.filterIsInstance<PackageDto.MetaData>().first()
        val firstChunk = chunks.filterIsInstance<PackageDto.Chunk>().first()
        chunks[chunks.indexOf(firstChunk)] = firstChunk.copy(chunkData = "tampered".toByteArray().encodeBase64())

        val assembledMessage = assembleChunks(metaData.messageId, chunks.filterIsInstance<PackageDto.Chunk>())
        val result = verifyAssembledMessage(assembledMessage, metaData.hashOfMessage)

        // then
        Assert.assertTrue(result.isFailure)
    }
}
