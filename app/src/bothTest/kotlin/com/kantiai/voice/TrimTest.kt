package com.kantiai.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class TrimTest {
    /** Loud and quiet parts in milliseconds, quiet first. */
    private fun sound(vararg ms: Int) = ms.flatMapIndexed { k, n -> List(n * 24) { if (k % 2 == 0) 0 else if (it % 2 == 0) 900 else -900 } }.map { it.toShort() }.toShortArray()
    private fun left(vararg ms: Int) = Engine.trim(sound(*ms)).size / 24

    // 10 ms stay in front of the words and 15 ms behind them.
    @Test fun silenceAtBothEnds() = assertEquals(10 + 500 + 15, left(200, 500, 220))
    @Test fun nothingButSilence() = assertEquals(0, left(300))
    @Test fun noiseAtTheEnd() = assertEquals(10 + 500 + 15, left(200, 500, 220, 40))
    @Test fun noiseAtTheStart() = assertEquals(10 + 500 + 15, left(0, 10, 80, 500, 220))
    @Test fun aNoiseAlmostAtTheEnd() = assertEquals(10 + 500 + 15, left(200, 500, 230, 5, 10))
    @Test fun lastSoundOfAWordStays() = assertEquals(10 + 500 + 80 + 30 + 15, left(200, 500, 80, 30, 200))
    @Test fun shortWordStays() = assertEquals(10 + 40 + 15, left(200, 40, 200))
    @Test fun shortWordAtTheEdgeStays() = assertEquals(40, left(0, 40))
    @Test fun secondHalfOfALineStays() = assertEquals(500 + 200 + 300, left(0, 500, 200, 300))
}
