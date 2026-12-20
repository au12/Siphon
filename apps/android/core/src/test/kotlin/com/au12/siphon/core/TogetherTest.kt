package com.au12.siphon.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TogetherTest {
    @Test
    fun messagesRoundTrip() {
        val m = Together.Message("hello", name = "Pixel", title = "Northbound", serverId = "s1", ratingKey = "1005", playing = true, pos = 12.3456)
        val wire = Together.encode(m)
        assertEquals('\n', wire.last())
        assertEquals(m, Together.decode(wire))
        assertNull(Together.decode("not json"))
        assertEquals(1.235, Together.Message.state(false, 1.23456).pos)
    }

    @Test
    fun adjust() {
        assertEquals(Together.Action.None, Together.adjust(10.0, true, 10.2, true, 0.1))
        assertEquals(Together.Action.Seek(20.5, true), Together.adjust(10.0, true, 20.0, true, 0.5))
        assertEquals(Together.Action.Pause, Together.adjust(10.0, true, 10.0, false, 0.5))
        assertEquals(Together.Action.Play, Together.adjust(10.0, false, 10.3, true, 0.2))
        assertEquals(Together.Action.Seek(5.0, false), Together.adjust(50.0, false, 5.0, false, 3.0))
    }
}
