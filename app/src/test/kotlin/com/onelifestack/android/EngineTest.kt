package com.onelifestack.android

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineTest {
    @Test fun `version code follows the house rule`() = assertEquals(10203, Engine.versionCode(1, 2, 3))
}
