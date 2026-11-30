package com.onelifestack.android

/** Pure rules live here: no Android, no clock. Every rule starts as a failing test in EngineTest. */
object Engine {
    fun versionCode(major: Int, minor: Int, patch: Int) = major * 10000 + minor * 100 + patch
}
