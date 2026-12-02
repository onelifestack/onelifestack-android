package com.onelifestack.android.data

import com.onelifestack.android.account.Secrets

/**
 * Keeps one open database whose key lives in [Secrets] under [name], and never lets it outlive that key. Each [get]
 * reads the stored key: the same as the one open → the open database. Gone (the secrets were cleared: the account
 * left, or a join wiped leftovers) or different → the open one is closed and its file deleted (nothing can read it
 * any more), and a new one starts under a new key. So a cleared key can't leave a database open that the next process
 * would find unreadable, and a new account never sees the last one's rows. Pure: the tests run it on the JVM.
 */
class KeyedOpener<T>(
    private val name: String,
    private val open: (ByteArray) -> T,
    private val close: (T) -> Unit,
    private val deleteFile: () -> Unit,
    private val newKey: () -> ByteArray,
) {
    private var current: Pair<ByteArray, T>? = null

    @Synchronized
    fun get(secrets: Secrets): T {
        val stored = secrets.get(name)
        current?.let { (key, db) ->
            if (stored != null && stored.contentEquals(key)) return db
            wipe() // its key is gone or replaced: the file can't be read any more
        }
        val key = stored ?: newKey().also {
            deleteFile() // a file left without its key can't be read
            secrets.putAll(mapOf(name to it))
        }
        // a copy: an opener may zero the array it is given once the database is open
        return open(key.copyOf()).also { current = key to it }
    }

    /** Closes and deletes the database; the next [get] starts a new one (under the stored key, or a new one). */
    @Synchronized
    fun wipe() {
        current?.let { (_, db) -> runCatching { close(db) } }
        current = null
        deleteFile()
    }
}
