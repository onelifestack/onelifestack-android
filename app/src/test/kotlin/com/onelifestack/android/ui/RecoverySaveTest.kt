package com.onelifestack.android.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** Issue #17, PR #18 review follow-up 1: the Save launcher of the recovery code. */
class RecoverySaveTest {
    @Test fun aWrittenFileSaysWrittenWithoutPromisingMore() = runTest {
        val out = ByteArrayOutputStream()
        assertEquals("File written. Keep it somewhere safe.", RecoverySave.write(Dispatchers.Unconfined, { out }, "code"))
        assertEquals("code", out.toString())
    }

    @Test fun aProviderStreamThatThrowsOnCloseIsAFailure() = runTest {
        val stream = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun close() = throw IOException("upload failed")
        }
        assertEquals(RecoverySave.FAILED, RecoverySave.write(Dispatchers.Unconfined, { stream }, "code"))
    }

    @Test fun noStreamIsAFailure() = runTest {
        assertEquals(RecoverySave.FAILED, RecoverySave.write(Dispatchers.Unconfined, { null }, "code"))
    }

    @Test fun aCancelDuringTheWriteIsACancelNotAFailureNote() = runTest {
        val stream = object : OutputStream() {
            override fun write(b: Int) = throw CancellationException("left the screen")
        }
        val job = async { runCatching { RecoverySave.write(Dispatchers.Unconfined, { stream }, "code") } }
        val result = job.await()
        assertTrue("the cancel is rethrown", result.exceptionOrNull() is CancellationException)
        assertFalse(result.getOrNull() == RecoverySave.FAILED)
    }
}
