package com.onelifestack.wellbeing.data

import com.onelifestack.account.Secrets
import com.onelifestack.account.SecretsLost

/**
 * Keeps one open database whose key lives in [Secrets] under [name], and never lets it outlive that key. Each [get]
 * reads the stored key: the same as the one open → the open database. Gone (the secrets were cleared: the Keystore key
 * was lost) or different → the open one is closed and its file deleted (nothing can read it any more), and a new one
 * starts under a new key. So a cleared key can't leave a database open that the next process would find unreadable.
 * When that deletes a database that was there (open here, or a file on disk), [reset] is called once: the person is
 * told their history on this phone was reset, never left to find it gone. A first start (no file yet) is no reset.
 * Pure: the tests run it on the JVM.
 */
class KeyedOpener<T>(
    private val name: String,
    private val open: (ByteArray) -> T,
    private val close: (T) -> Unit,
    private val deleteFile: () -> Unit,
    private val newKey: () -> ByteArray,
    private val fileExists: () -> Boolean = { false },
    private val reset: () -> Unit = {},
) {
    private var current: Pair<ByteArray, T>? = null

    @Synchronized
    fun get(secrets: Secrets): T {
        val stored = secrets.get(name)
        var had = false
        current?.let { (key, db) ->
            if (stored != null && stored.contentEquals(key)) return db
            had = true
            wipe() // its key is gone or replaced: the file can't be read any more
        }
        val key = stored ?: newKey().also {
            if (had || fileExists()) reset()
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

/**
 * This app's secrets when the Keystore key that wraps them is lost (a key-store reset, an OEM bug): a read that throws
 * [SecretsLost] clears the store (its values can never be read again) and calls [reset], then answers null, so the app
 * starts afresh (onboarding, a new database key) and says so once, instead of failing on every screen.
 */
class ResetOnLoss(private val inner: Secrets, private val reset: () -> Unit) : Secrets by inner {
    override fun get(name: String): ByteArray? = try {
        inner.get(name)
    } catch (e: SecretsLost) {
        synchronized(this) {
            runCatching { inner.clear() }
            reset()
        }
        inner.get(name)
    }
}
