package com.onelifestack.android.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/**
 * Writes the recovery file to the place the person picked, off the main thread, and says how it went. "Written", not
 * "saved": a cloud provider may still fail to upload it after the stream closes (PR #18 review follow-up 1). A
 * cancel (the screen left) is a cancel, never a failure note.
 */
object RecoverySave {
    const val WRITTEN = "File written. Keep it somewhere safe."
    const val FAILED = "The file couldn't be saved. Try again, or copy the code."

    suspend fun write(dispatcher: CoroutineDispatcher, open: () -> OutputStream?, text: String): String = try {
        withContext(dispatcher) {
            (open() ?: throw IOException("no stream")).use { it.write(text.encodeToByteArray()) }
        }
        WRITTEN
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FAILED
    }
}
