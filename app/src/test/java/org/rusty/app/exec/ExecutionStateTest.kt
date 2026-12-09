package org.rusty.app.exec

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionStateTest {

    @Test
    fun finishedWithZeroIsSuccess() {
        assertTrue(ExecutionState.Finished(0).isSuccess)
    }

    @Test
    fun finishedWithNonZeroIsNotSuccess() {
        assertFalse(ExecutionState.Finished(1).isSuccess)
    }

    @Test
    fun failedIsNotSuccess() {
        assertFalse(ExecutionState.Failed("boom").isSuccess)
    }

    @Test
    fun idleAndRunningAreNotSuccess() {
        assertFalse(ExecutionState.Idle.isSuccess)
        assertFalse(ExecutionState.Running.isSuccess)
    }
}
