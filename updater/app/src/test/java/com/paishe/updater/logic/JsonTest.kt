package com.paishe.updater.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JsonTest {
    @Test fun readsAllKinds() {
        val v = Json.parse("""{"a":1,"b":-2.5,"c":"x\"y\u0041\n","d":[true,false,null],"e":{}}""") as Map<*, *>
        assertEquals(1L, v["a"])
        assertEquals(-2.5, v["b"])
        assertEquals("x\"yA\n", v["c"])
        assertEquals(listOf(true, false, null), v["d"])
        assertEquals(emptyMap<String, Any?>(), v["e"])
    }

    @Test fun refusesBrokenText() {
        for (bad in listOf("", "{", "{\"a\":}", "[1,]", "{\"a\":1}x", "tru", "\"abc", "{a:1}", "[" .repeat(50) + "]".repeat(50), "99999999999999999999")) {
            assertThrows(bad, JsonError::class.java) { Json.parse(bad) }
        }
    }
}
