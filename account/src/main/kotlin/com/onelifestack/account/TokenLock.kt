package com.onelifestack.account

/**
 * The lock every write to the phone's tokens takes ([Secrets.ACCESS], [Secrets.REFRESH], [Secrets.ACCESS_UNTIL]): the
 * [TokenHolder]'s refresh lock, so a refresh's older answer never lands over a newer sign-in or a sign-out. [block]
 * reads and writes [Secrets] only; never a network call (every API call takes this lock for its bearer). Not
 * reentrant: never call into the [TokenHolder] from [block].
 */
interface TokenLock {
    suspend fun <T> locked(block: () -> T): T

    companion object {
        /** No lock: for code with no token holder (the JVM tests that never refresh). */
        val NONE: TokenLock = object : TokenLock {
            override suspend fun <T> locked(block: () -> T): T = block()
        }
    }
}
