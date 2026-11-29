package com.usepocket.geologger

import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.walk.WalkDetector
import com.usepocket.geologger.walk.WalkEvent
import com.usepocket.geologger.walk.WalkQuality
import com.usepocket.geologger.walk.WalkQuality.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WalkQualityTest {
    init { I18n.mode = "en" }

    private val min10 = 10 * 60_000L

    @Test
    fun `ふつうの散歩とランニングは残す`() {
        // 10 分で 800m（4.8km/h）、1150 歩（歩幅 0.70m、115 歩/分）
        assertNull(WalkQuality.check(800.0, 100, 1150, min10))
        // 10 分で 1.8km（10.8km/h）、1650 歩（歩幅 1.09m、165 歩/分）
        assertNull(WalkQuality.check(1800.0, 100, 1650, min10))
    }

    @Test
    fun `基準ごとに外す`() {
        assertEquals(Reason.TOO_SLOW, WalkQuality.check(400.0, 100, 1000, min10))      // 2.4km/h
        assertEquals(Reason.TOO_FAST, WalkQuality.check(4000.0, 100, 1000, min10))     // 24km/h
        assertEquals(Reason.STRIDE_SHORT, WalkQuality.check(600.0, 100, 2500, min10))  // 0.24m
        assertEquals(Reason.STRIDE_LONG, WalkQuality.check(3000.0, 100, 700, min10))   // 18km/h, 4.3m
        assertEquals(Reason.LOW_CADENCE, WalkQuality.check(800.0, 100, 500, min10))    // 50 歩/分
    }

    @Test
    fun `GPS が無い歩行はピッチだけで判断する`() {
        assertNull(WalkQuality.check(0.0, 0, 1100, min10))
        assertEquals(Reason.LOW_CADENCE, WalkQuality.check(0.0, 0, 400, min10))
    }

    @Test
    fun `手動の記録には当てない`() {
        val w = Walk(1, 0, 600, 100, 50.0, 100, true, manual = true)
        assertNull(WalkQuality.check(w))
        assertEquals(Reason.LOW_CADENCE, WalkQuality.check(w.copy(manual = false)))
    }

    @Test
    fun `立ち止まっていた時間を数え、歩いていた時間で測る`() {
        val t0 = 1_800_000_000_000L
        val d = WalkDetector()
        for (i in 0 until 600) d.onSteps(t0 + i * 500L, 1)          // 5 分歩く
        val last = t0 + 599 * 500L
        d.tick(last + 61_000)                                       // 一時停止
        val back = last + 120_000                                   // 2 分立ち止まって
        for (i in 0 until 600) d.onSteps(back + i * 500L, 1)        // また 5 分歩く
        val e = d.finish(back + 599 * 500L) as WalkEvent.Ended
        assertEquals(120_000L, e.pausedMs)
        assertEquals(e.durationMs - 120_000L, e.activeMs)
        // 全体の時間だと 3km/h を割るが、歩いていた時間なら割らない距離
        val dist = 520.0                                            // 10 分歩いて 520m = 3.1km/h
        assertNull(WalkQuality.check(dist, 100, e.steps, e.activeMs))
        assertEquals(Reason.TOO_SLOW, WalkQuality.check(dist, 100, e.steps, e.durationMs))
    }
}
