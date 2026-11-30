package com.usepocket.geologger

import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.walk.Metric
import com.usepocket.geologger.walk.WalkCriteria
import com.usepocket.geologger.walk.WalkDetector
import com.usepocket.geologger.walk.WalkEvent
import com.usepocket.geologger.walk.WalkQuality
import com.usepocket.geologger.walk.WalkQuality.Reason
import com.usepocket.geologger.walk.WalkSample
import com.usepocket.geologger.walk.WalkSeries
import com.usepocket.geologger.walk.XAxis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkQualityTest {
    init { I18n.mode = "en" }

    private val min10 = 10 * 60_000L
    /** 距離・時間の下限だけ外した条件（速度・歩幅・ピッチの判定を見るため） */
    private val noFloor = WalkCriteria(minDistanceM = 0, minDurationMin = 0)

    @Test
    fun `ふつうの散歩とランニングは残す`() {
        // 10 分で 800m（4.8km/h）、1150 歩（歩幅 0.70m、115 歩/分）
        assertNull(WalkQuality.check(800.0, 100, 1150, min10))
        // 10 分で 1.8km（10.8km/h）、1650 歩（歩幅 1.09m、165 歩/分）
        assertNull(WalkQuality.check(1800.0, 100, 1650, min10))
    }

    @Test
    fun `既定では500m未満・5分未満を外す`() {
        assertEquals(Reason.TOO_SHORT_DISTANCE, WalkQuality.check(450.0, 100, 650, 6 * 60_000L))
        assertEquals(Reason.TOO_SHORT_TIME, WalkQuality.check(600.0, 100, 500, 4 * 60_000L))
        // 全体では 5 分を超えていれば、歩いていた時間が短くても時間では外さない
        assertNull(WalkQuality.check(600.0, 100, 500, 4 * 60_000L, WalkCriteria.DEFAULT, 6 * 60_000L))
    }

    @Test
    fun `基準ごとに外す`() {
        assertEquals(Reason.TOO_SLOW, WalkQuality.check(400.0, 100, 1000, min10, noFloor))      // 2.4km/h
        assertEquals(Reason.TOO_FAST, WalkQuality.check(4000.0, 100, 1000, min10, noFloor))     // 24km/h
        assertEquals(Reason.STRIDE_SHORT, WalkQuality.check(600.0, 100, 2500, min10, noFloor))  // 0.24m
        assertEquals(Reason.STRIDE_LONG, WalkQuality.check(3000.0, 100, 700, min10, noFloor))   // 18km/h, 4.3m
        assertEquals(Reason.LOW_CADENCE, WalkQuality.check(800.0, 100, 500, min10, noFloor))    // 50 歩/分
    }

    @Test
    fun `設定で変えた値とオフが効く`() {
        // 2.4km/h は既定では外れるが、下限 2km/h なら残る
        assertNull(WalkQuality.check(400.0, 100, 1000, min10, noFloor.copy(minSpeedKmh = 2)))
        // 24km/h は上限オフなら残る
        assertNull(WalkQuality.check(4000.0, 100, 2000, min10, noFloor.copy(maxSpeedKmh = 0, maxStrideCm = 250)))
        // 条件をすべてオフにすれば何でも残る
        val none = WalkCriteria(0, 0, 0, 0, 0, 0, 0)
        assertNull(WalkQuality.check(10.0, 100, 10, min10, none))
        // 距離の下限 1km
        assertEquals(Reason.TOO_SHORT_DISTANCE, WalkQuality.check(800.0, 100, 1150, min10, WalkCriteria(minDistanceM = 1000)))
    }

    @Test
    fun `GPS が無い歩行は歩数からの距離と時間とピッチだけで判断する`() {
        assertNull(WalkQuality.check(0.0, 0, 1100, min10))                                   // 770m 相当
        assertEquals(Reason.TOO_SHORT_DISTANCE, WalkQuality.check(0.0, 0, 600, min10))       // 420m 相当
        assertEquals(Reason.LOW_CADENCE, WalkQuality.check(0.0, 0, 400, min10, noFloor))
    }

    @Test
    fun `手動の記録には当てない`() {
        val w = Walk(1, 0, 600, 100, 50.0, 100, true, manual = true)
        assertNull(WalkQuality.check(w))
        assertTrue(WalkQuality.check(w.copy(manual = false)) != null)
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
        assertNull(WalkQuality.check(dist, 100, e.steps, e.activeMs, WalkCriteria.DEFAULT, e.durationMs))
        assertEquals(Reason.TOO_SLOW, WalkQuality.check(dist, 100, e.steps, e.durationMs))
    }
}

class WalkProfileTest {
    init { I18n.mode = "en" }

    private val start = 1_800_000_000L

    /** 10 秒ごとに、速さ mps・歩幅 strideM で sec 秒歩いたサンプル */
    private fun samples(sec: Int, mps: Double, strideM: Double) =
        (1..sec / 10).map { k -> WalkSample(start + 10L * k, mps * 10 * k, (mps * 10 * k / strideM).toInt()) }

    @Test
    fun `横軸を距離にすると100mごとの点になる`() {
        val smp = samples(800, 1.25, 0.70)                          // 1km を 4.5km/h で
        val sp = WalkSeries.profile(smp, start, start + 800, XAxis.DISTANCE, Metric.SPEED)
        assertEquals(10, sp.size)
        assertEquals(0.05, sp.first().x, 0.001)                     // 最初の区間の真ん中 = 50m
        sp.forEach { assertEquals(4.5, it.value!!, 0.05) }
        val cad = WalkSeries.profile(smp, start, start + 800, XAxis.DISTANCE, Metric.CADENCE)
        cad.forEach { assertEquals(1.25 / 0.70 * 60, it.value!!, 1.5) }   // 約 107 歩/分
        val st = WalkSeries.profile(smp, start, start + 800, XAxis.DISTANCE, Metric.STRIDE)
        st.forEach { assertEquals(0.70, it.value!!, 0.02) }
    }

    @Test
    fun `横軸を時間にしたときもピッチが出る`() {
        val smp = samples(600, 1.25, 0.70)
        val cad = WalkSeries.profile(smp, start, start + 600, XAxis.TIME, Metric.CADENCE)
        assertEquals(10, cad.size)
        cad.forEach { assertEquals(107.1, it.value!!, 1.5) }
    }

    @Test
    fun `重ねるときは区間の長さをそろえられる`() {
        val smp = samples(800, 1.25, 0.70)
        val sp = WalkSeries.profile(smp, start, start + 800, XAxis.DISTANCE, Metric.SPEED, bucket = 250.0)
        assertEquals(4, sp.size)
        assertEquals(250, WalkSeries.bucketM(12_000.0).toInt())
        assertEquals(100, WalkSeries.bucketM(3_000.0).toInt())
    }

    @Test
    fun `立ち止まった区間は距離の横軸では速度が下がる`() {
        // 500m 歩いて 2 分止まり、また 500m
        val a = (1..40).map { k -> WalkSample(start + 10L * k, 12.5 * k, (12.5 * k / 0.7).toInt()) }
        val l = a.last()
        val stand = (1..12).map { WalkSample(l.t + 10L * it, l.distM, l.steps) }
        val b = (1..40).map { k -> WalkSample(stand.last().t + 10L * k, l.distM + 12.5 * k, l.steps + (12.5 * k / 0.7).toInt()) }
        val end = b.last().t
        val sp = WalkSeries.profile(a + stand + b, start, end, XAxis.DISTANCE, Metric.SPEED)
        assertEquals(4.5, sp[4].value!!, 0.05)                      // 400〜500m は着くまで歩いている
        assertTrue(sp[5].value!! < 2.5)                             // 立ち止まりは 500〜600m の区間に入る
        assertEquals(4.5, sp[2].value!!, 0.05)
    }
}
