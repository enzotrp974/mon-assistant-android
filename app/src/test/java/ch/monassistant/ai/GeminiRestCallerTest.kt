package ch.monassistant.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GeminiRestCallerTest {

    @Test
    fun goodAnswerNeverCallsTheBackup() = runBlocking {
        var isBackupCalled = false

        val reply = firstGoodReply(1_000, main = { WebReply(200, "principal") }, backup = {
            isBackupCalled = true
            WebReply(200, "secours")
        })

        assertEquals("principal", reply.body)
        assertFalse(isBackupCalled)
    }

    @Test
    fun saturatedModelIsReplacedAtOnce() = runBlocking {
        for (code in listOf(0, 404, 429, 503)) {
            val reply = firstGoodReply(60_000, main = { WebReply(code, "") }, backup = { WebReply(200, "secours") })
            assertEquals("secours", reply.body)
        }
    }

    @Test
    fun slowModelLosesTheRaceAndIsAbandoned() = runBlocking {
        val abandoned = CompletableDeferred<Boolean>()

        val reply = firstGoodReply(20, main = {
            try {
                delay(60_000)
                WebReply(200, "trop tard")
            } finally {
                abandoned.complete(true)
            }
        }, backup = { WebReply(200, "secours") })

        assertEquals("secours", reply.body)
        assertEquals(true, abandoned.await())
    }

    @Test
    fun failedBackupLeavesTimeToTheMainModel() = runBlocking {
        val reply = firstGoodReply(20, main = {
            delay(100)
            WebReply(200, "principal")
        }, backup = { WebReply(503, "") })

        assertEquals("principal", reply.body)
    }

    @Test
    fun refusedKeyIsNotRetriedElsewhere() = runBlocking {
        val reply = firstGoodReply(1_000, main = { WebReply(403, "") }, backup = { error("jamais appelé") })

        assertEquals(403, reply.code)
    }

    @Test
    fun whenBothFailTheFirstReasonIsKept() = runBlocking {
        val reply = firstGoodReply(1_000, main = { WebReply(429, "") }, backup = { WebReply(0, "") })

        assertEquals(429, reply.code)
    }
}
