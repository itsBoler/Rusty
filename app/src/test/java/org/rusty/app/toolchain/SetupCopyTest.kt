package org.rusty.app.toolchain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupCopyTest {
    @Test
    fun freeSpaceLineWarnsWhenBelowRequirement() {
        assertTrue(SetupCopy.freeSpaceLine(1_000_000_000L).contains("not enough"))
        assertTrue(SetupCopy.freeSpaceLine(4_000_000_000L).contains("needs about 2.5 GB"))
    }

    @Test
    fun failureCopyGivesOneNextStep() {
        assertTrue(SetupCopy.toolchainFailure("no internet").contains("tap Retry"))
        assertTrue(SetupCopy.warmUpFailure().contains("tap Retry"))
        assertFalse(SetupCopy.DOWNLOAD_SIZE_LINE.isBlank())
    }

    @Test
    fun downloadProgressHasSizeAndPercentage() {
        val line = SetupCopy.downloadProgress(290L * 1024 * 1024, 470L * 1024 * 1024)
        assertTrue(line.contains("61%"))
        assertTrue(line.contains("470 MB"))
        assertTrue(line.contains("resumes"))
    }

    @Test
    fun meteredNoticeOnlyAppearsOnMeteredConnections() {
        assertTrue(SetupCopy.meteredNotice(true)!!.contains("metered"))
        assertTrue(SetupCopy.meteredNotice(true)!!.contains("470 MB"))
        assertEquals(null, SetupCopy.meteredNotice(false))
    }
}
