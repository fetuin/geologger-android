package com.usepocket.geologger

import com.usepocket.geologger.walk.StepAccumulator
import com.usepocket.geologger.walk.StepBins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepLogTest {
    private val t0 = 1_800_000_000L / 60 * 60      // 分の頭

    @Test
    fun `届いた歩数をその時刻の分ごとに足す`() {
        val a = StepAccumulator()
        a.add(t0 * 1000 + 5_000, 10)
        a.add(t0 * 1000 + 59_000, 3)
        a.add((t0 + 60) * 1000 + 1_000, 7)
        a.add(t0 * 1000, 0)                          // 0 歩は無視
        val m = a.drain()
        assertEquals(mapOf(t0 to 13, t0 + 60 to 7), m)
        assertTrue(a.isEmpty)
        assertTrue(a.drain().isEmpty())
    }

    @Test
    fun `1分ごとの棒と、計測していなかった時間`() {
        val minutes = mapOf(t0 to 100, t0 + 120 to 50)
        // t0〜t0+180 は計測、t0+180〜t0+300 は計測していない
        val bins = StepBins.build(minutes, listOf(t0 to t0 + 180), t0, t0 + 300, 60)
        assertEquals(5, bins.size)
        assertEquals(listOf(100, 0, 50, 0, 0), bins.map { it.steps })
        assertEquals(listOf(1.0, 1.0, 1.0, 0.0, 0.0), bins.map { it.coverage })
    }

    @Test
    fun `歩数がある分は計測区間が無くても計測扱い`() {
        val bins = StepBins.build(mapOf(t0 to 30), emptyList(), t0, t0 + 60, 60)
        assertTrue(bins[0].coverage >= 0.5)
    }

    @Test
    fun `3時間は180本`() {
        val now = t0 + 3 * 3600
        val bins = StepBins.build(emptyMap(), listOf(t0 to now), now - 3 * 3600, now, 60)
        assertEquals(180, bins.size)
        assertTrue(bins.all { it.coverage == 1.0 && it.steps == 0 })
    }

    @Test
    fun `5分ごとにまとめることもできる`() {
        val minutes = (0 until 10).associate { (t0 + it * 60) to 10 }
        val bins = StepBins.build(minutes, listOf(t0 to t0 + 600), t0, t0 + 600, 300)
        assertEquals(listOf(50, 50), bins.map { it.steps })
    }
}
