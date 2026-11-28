package com.usepocket.geologger

import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.walk.WalkDetector
import com.usepocket.geologger.walk.WalkEvent
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkSample
import com.usepocket.geologger.walk.WalkSeries
import com.usepocket.geologger.walk.WalkState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkManualTest {
    init { I18n.mode = "en" }

    private val t0 = 1_800_000_000_000L

    @Test
    fun `手動で始めると歩数が無くても続き、押した時刻で終わる`() {
        val d = WalkDetector()
        assertEquals(listOf<WalkEvent>(WalkEvent.Started(t0)), d.manualStart(t0))
        assertTrue(d.manual)
        // 10 分立ち止まっても一時停止・終了しない
        assertTrue(d.tick(t0 + 600_000).isEmpty())
        assertEquals(WalkState.WALKING, d.state)
        d.onSteps(t0 + 610_000, 30)
        val e = d.manualStop(t0 + 900_000)!!
        assertEquals(t0, e.startMs)
        assertEquals(t0 + 900_000, e.endMs)
        assertEquals(30, e.steps)
        assertTrue(e.manual)
        assertTrue(e.worthKeeping)           // 短くても手動は残す
        assertEquals(WalkState.IDLE, d.state)
        assertFalse(d.manual)
    }

    @Test
    fun `自動の歩行の途中で手動に切り替えると止まらなくなる`() {
        val d = WalkDetector()
        for (i in 0 until 40) d.onSteps(t0 + i * 500L, 1)
        assertEquals(WalkState.WALKING, d.state)
        d.manualStart(t0 + 20_000)
        assertTrue(d.tick(t0 + 400_000).isEmpty())
        assertEquals(t0, d.manualStop(t0 + 400_000)!!.startMs)
    }

    @Test
    fun `一時停止中に手動で始めると同じ1回の再開になる`() {
        val d = WalkDetector()
        for (i in 0 until 40) d.onSteps(t0 + i * 500L, 1)
        d.tick(t0 + 100_000)
        assertEquals(WalkState.PAUSED, d.state)
        assertEquals(listOf<WalkEvent>(WalkEvent.Resumed), d.manualStart(t0 + 110_000))
    }

    @Test
    fun `検知オフなら歩数が来ても自動では始めない`() {
        val d = WalkDetector()
        d.autoStart = false
        for (i in 0 until 100) assertTrue(d.onSteps(t0 + i * 500L, 1).isEmpty())
        assertEquals(WalkState.IDLE, d.state)
        // 手動なら歩数を数える
        d.manualStart(t0 + 60_000)
        d.onSteps(t0 + 61_000, 12)
        assertEquals(12, d.steps)
    }

    @Test
    fun `止まっているときの手動終了は何もしない`() {
        assertNull(WalkDetector().manualStop(t0))
    }
}

class WalkSeriesTest {
    init { I18n.mode = "en" }

    private val start = 1_800_000_000L

    /** 10 秒ごとに、速さ mps・歩幅 strideM で歩いたサンプル */
    private fun samples(sec: Int, mps: Double, strideM: Double, from: Long = start, d0: Double = 0.0, s0: Int = 0) =
        (1..sec / 10).map { k ->
            val d = d0 + mps * 10 * k
            WalkSample(from + 10L * k, d, s0 + (mps * 10 * k / strideM).toInt())
        }

    @Test
    fun `区間の長さは1分以上で、点は50個ほどに収まる`() {
        assertEquals(60, WalkSeries.bucketSec(10 * 60))
        assertEquals(60, WalkSeries.bucketSec(50 * 60))
        assertEquals(90, WalkSeries.bucketSec(70 * 60))
        assertEquals(180, WalkSeries.bucketSec(150 * 60))
    }

    @Test
    fun `一定の速さなら速度と歩幅がそのまま出る`() {
        val smp = samples(600, 1.25, 0.70)    // 時速 4.5km、歩幅 0.70m を 10 分
        val r = WalkSeries.build(smp, start, start + 600)
        assertEquals(10, r.speed.size)
        r.speed.forEach { assertEquals(4.5, it.value!!, 0.05) }
        r.stride.forEach { assertEquals(0.70, it.value!!, 0.02) }
        assertEquals(0.5, r.speed.first().minute, 0.001)
    }

    @Test
    fun `立ち止まった区間は速度0、歩幅は出さない`() {
        val walk1 = samples(180, 1.25, 0.7)
        val last = walk1.last()
        // 3〜5 分は止まっている（サンプルは来るが増えない）
        val stand = (1..12).map { WalkSample(last.t + 10L * it, last.distM, last.steps) }
        val walk2 = samples(180, 1.25, 0.7, from = stand.last().t, d0 = last.distM, s0 = last.steps)
        val r = WalkSeries.build(walk1 + stand + walk2, start, start + 480)
        assertEquals(0.0, r.speed[3].value!!, 0.001)
        assertNull(r.stride[3].value)
        assertEquals(4.5, r.speed[6].value!!, 0.05)
    }

    @Test
    fun `GPSの飛びのような歩幅は捨てる`() {
        val smp = listOf(WalkSample(start + 60, 400.0, 30))   // 30 歩で 400m
        val r = WalkSeries.build(smp, start, start + 60)
        assertNull(r.stride[0].value)
    }

    @Test
    fun `サンプルが無ければ空`() {
        val r = WalkSeries.build(emptyList(), start, start + 600)
        assertTrue(r.speed.isEmpty())
    }

    @Test
    fun `平均歩幅とピッチ`() {
        assertEquals(0.7, WalkSeries.avgStride(700.0, 50, 1000)!!, 0.001)
        assertNull(WalkSeries.avgStride(700.0, 1, 1000))      // GPS が取れていない
        assertNull(WalkSeries.avgStride(700.0, 50, 0))        // 歩数なし
        assertEquals(110.0, WalkSeries.cadence(1100, 10 * 60_000L)!!, 0.001)
        assertEquals("0.70 m", WalkFormat.stride(0.7))
        assertEquals("--", WalkFormat.stride(null))
        assertEquals("110 /min", WalkFormat.cadence(110.0))
    }
}

class I18nTest {
    @After
    fun back() { I18n.mode = "en" }

    @Test
    fun `日本語に切り替えると書式も変わる`() {
        I18n.mode = "ja"
        assertEquals("19分05秒", WalkFormat.duration((19 * 60 + 5) * 1000L))
        assertEquals("1時間05分", WalkFormat.duration((3600 + 5 * 60) * 1000L))
        assertEquals("10 分前", Geo.formatAgo(1000 - 600, 1000))
        assertEquals("110 歩/分", WalkFormat.cadence(110.0))
        I18n.mode = "en"
        assertEquals("19 min 05 s", WalkFormat.duration((19 * 60 + 5) * 1000L))
        assertEquals("10 min ago", Geo.formatAgo(1000 - 600, 1000))
    }

    @Test
    fun `不正な設定値は auto に戻す`() {
        assertEquals("auto", I18n.normalize("fr"))
        assertEquals("auto", I18n.normalize(null))
        assertEquals("ja", I18n.normalize("ja"))
    }
}
