package com.onelifestack.core.contract

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Device re-bind proof (contract/README.md "Device re-bind"). */
object Rebind {
    /** Base64 Ed25519 over `ols-rebind|<userId>|<deviceId>|<atMs>`. */
    fun proof(signSeed: ByteArray, userId: String, deviceId: String, atMs: Long): String {
        require('|' !in userId && '|' !in deviceId) { "bad_id" }
        return B64.encode(Ed25519Sig.sign(signSeed, "ols-rebind|$userId|$deviceId|$atMs".encodeToByteArray()))
    }

    /**
     * The server's clock from an HTTP `Date` header (the proof's `at` must be within 5 minutes of it), or null.
     * Whole seconds only, and the server accepts only an `at` above the last accepted one: use it to correct the
     * local clock's offset, not as `at` itself, or two re-binds in the same second collide.
     */
    fun serverTimeMs(dateHeader: String?): Long? {
        if (dateHeader == null) return null
        return try {
            ZonedDateTime.parse(dateHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }
    }
}
