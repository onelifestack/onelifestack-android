package com.onelifestack.core.contract

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/** The hybrid logical clock against the vendored Pocketful vectors, and Change.fromJson's type set. */
class HlcTest {
    private val vectors = JSONObject(
        checkNotNull(javaClass.getResourceAsStream("/contract/pocketful-v1.json")) { "pocketful-v1.json missing" }
            .readBytes().decodeToString(),
    )

    @Test fun `every vendored hlc vector gives its expected value`() {
        val cases = vectors.getJSONArray("hlc")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val prev = if (c.isNull("prev")) null else c.getString("prev")
            assertEquals("case $i", c.getString("expect"), Hlc.now(prev, c.getString("deviceId"), c.getLong("nowMs")))
        }
    }

    private fun change(t: String) = Json.parse("""{"t":"$t","id":"x","hlc":"h","body":{}}""")

    @Test fun `a custom type set accepts its types and rejects others`() {
        val types = setOf("deck", "card")
        assertEquals("deck", Change.fromJson(change("deck"), types).t)
        assertThrows(CannotOpen::class.java) { Change.fromJson(change("usage_hour"), types) }
    }

    @Test fun `the default type set is still Well Being's`() {
        assertEquals("usage_hour", Change.fromJson(change("usage_hour")).t)
        assertThrows(CannotOpen::class.java) { Change.fromJson(change("deck")) }
    }
}
