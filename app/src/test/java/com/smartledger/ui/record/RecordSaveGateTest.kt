package com.smartledger.ui.record

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RecordSaveGateTest {
    @Test fun rapidRepeatWhileWritingIsIgnoredButNextFormCanSave() = runBlocking {
        val gate = RecordSaveGate()
        val saved = mutableListOf<Double>()
        val resume = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.submit(1.0) { resume.await(); saved.add(1.0) }
        }
        repeat(10) { gate.submit(1.0) { fail("second tap") } }
        resume.complete(Unit)
        first.join()
        gate.submit(2.0) { saved.add(2.0) }
        assertEquals(listOf(1.0, 2.0), saved)
    }

    @Test fun failedOrCancelledWriteUnlocksFormAndNonFiniteInputNeverReachesRoom() = runBlocking {
        val gate = RecordSaveGate()
        for (amount in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            gate.submit(amount) { fail("invalid amount") }
        }
        val failure = runCatching { gate.submit(1.0) { error("write failed") } }
        assertTrue(failure.isFailure)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { gate.submit(1.0) { awaitCancellation() } }
        job.cancelAndJoin()
        var saved = false
        gate.submit(1.0) { saved = true }
        assertTrue(saved)
    }
}
